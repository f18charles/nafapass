use anyhow::Result;
use booking::adapters::{broker, postgres, redis_holds};
use booking::config::Config;
use booking::state::AppState;
use booking::telemetry;
use booking::transport::http;
use tokio::net::TcpListener;
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() -> Result<()> {
    let config = Config::from_env()?;
    config.validate()?;
    init_tracing();

    let metrics = telemetry::install_metrics()?;
    let pool = postgres::connect(&config.database_url, 20).await?;
    postgres::migrate(&pool).await?;
    let redis = redis_holds::connect(&config.redis_url).await?;
    let rabbit = broker::connect(
        &config.rabbitmq_url,
        &config.rabbitmq_exchange,
        &config.rabbitmq_queue,
    )
    .await?;

    let state = AppState::new(pool, redis, rabbit, config.clone(), metrics);
    let app = http::router(state);

    let listener = TcpListener::bind(config.http_addr).await?;
    tracing::info!(addr = %config.http_addr, "booking service listening");
    axum::serve(listener, app)
        .with_graceful_shutdown(shutdown_signal())
        .await?;
    Ok(())
}

fn init_tracing() {
    let filter = EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info"));
    tracing_subscriber::fmt()
        .json()
        .with_env_filter(filter)
        .with_current_span(false)
        .with_span_list(false)
        .init();
}

async fn shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };

    #[cfg(unix)]
    let terminate = async {
        if let Ok(mut signal) =
            tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        {
            signal.recv().await;
        }
    };

    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();

    tokio::select! {
        _ = ctrl_c => {},
        _ = terminate => {},
    }
}
