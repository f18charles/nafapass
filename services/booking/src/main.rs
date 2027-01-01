use anyhow::Result;
use booking::adapters::{broker, postgres, redis_holds};
use booking::app::expire_orders;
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
        &broker::Topology {
            exchange: config.rabbitmq_exchange.clone(),
            queue: config.rabbitmq_queue.clone(),
            dlq_exchange: config.rabbitmq_dlq_exchange.clone(),
            dlq_queue: config.rabbitmq_dlq_queue.clone(),
            dlq_routing_key: config.rabbitmq_dlq_routing_key.clone(),
        },
    )
    .await?;

    let state = AppState::new(pool, redis, rabbit, config.clone(), metrics);
    spawn_hold_sweeper(state.clone());
    spawn_expiry_worker(state.clone());
    spawn_outbox_worker(state.clone());
    spawn_broker_consumer(state.clone());
    let app = http::router(state);

    let listener = TcpListener::bind(config.http_addr).await?;
    tracing::info!(addr = %config.http_addr, "booking service listening");
    axum::serve(listener, app)
        .with_graceful_shutdown(shutdown_signal())
        .await?;
    Ok(())
}

fn spawn_hold_sweeper(state: AppState) {
    tokio::spawn(async move {
        let interval = std::time::Duration::from_secs(5);
        loop {
            tokio::time::sleep(interval).await;
            let mut redis = state.redis.clone();
            match redis_holds::purge_expired(&mut redis, chrono::Utc::now().timestamp()).await {
                Ok(released) if released > 0 => {
                    tracing::info!(released, "purged expired seat holds");
                }
                Ok(_) => {}
                Err(error) => {
                    tracing::warn!(error = %error, "hold sweeper failed");
                }
            }
        }
    });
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

fn spawn_expiry_worker(state: AppState) {
    tokio::spawn(async move {
        let interval = std::time::Duration::from_millis(state.config.expiry_poll_ms.max(100));
        loop {
            tokio::time::sleep(interval).await;
            match expire_orders::expire_due_orders(&state).await {
                Ok(count) if count > 0 => {
                    tracing::info!(count, "expired unpaid orders");
                }
                Ok(_) => {}
                Err(error) => {
                    tracing::warn!(error = ?error, "order expiry worker failed");
                }
            }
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
