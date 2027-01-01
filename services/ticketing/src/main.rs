use anyhow::Result;
use ticketing::adapters::{broker, postgres};
use ticketing::config::Config;
use ticketing::state::AppState;
use ticketing::telemetry;
use ticketing::transport::http;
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
    let rabbit = broker::connect(
        &config.rabbitmq_url,
        &broker::Topology {
            exchange: config.rabbitmq_exchange.clone(),
            queue: config.rabbitmq_queue.clone(),
            dlq_exchange: config.rabbitmq_dlq_exchange.clone(),
            dlq_queue: config.rabbitmq_dlq_queue.clone(),
            dlq_routing_key: config.rabbitmq_dlq_routing_key.clone(),
        },
    )
    .await?;

    let state = AppState::new(pool, rabbit, config.clone(), metrics);
    spawn_outbox_worker(state.clone());
    spawn_broker_consumer(state.clone());
    let app = http::router(state);

    let listener = TcpListener::bind(config.http_addr).await?;
    tracing::info!(addr = %config.http_addr, "ticketing service listening");
    axum::serve(listener, app)
        .with_graceful_shutdown(shutdown_signal())
        .await?;
    Ok(())
}

fn spawn_outbox_worker(state: AppState) {
    tokio::spawn(async move {
        let interval = std::time::Duration::from_millis(state.config.outbox_poll_ms.max(50));
        loop {
            tokio::time::sleep(interval).await;
            match broker::publish_pending_once(&state).await {
                Ok(count) if count > 0 => {
                    tracing::info!(count, "published outbox messages");
                }
                Ok(_) => {}
                Err(error) => {
                    tracing::warn!(error = ?error, "outbox publisher failed");
                }
            }
        }
    });
}

fn spawn_broker_consumer(state: AppState) {
    tokio::spawn(async move {
        loop {
            broker::run_consumer(state.clone()).await;
            tokio::time::sleep(std::time::Duration::from_secs(1)).await;
        }
    });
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
