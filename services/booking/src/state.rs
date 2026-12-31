use std::sync::Arc;

use lapin::Connection;
use metrics_exporter_prometheus::PrometheusHandle;
use redis::aio::ConnectionManager;
use sqlx::postgres::PgPool;

use crate::config::Config;

#[derive(Clone)]
pub struct AppState {
    pub pool: PgPool,
    pub redis: ConnectionManager,
    pub rabbit: Arc<Connection>,
    pub config: Arc<Config>,
    pub metrics: PrometheusHandle,
}

impl AppState {
    pub fn new(
        pool: PgPool,
        redis: ConnectionManager,
        rabbit: Arc<Connection>,
        config: Config,
        metrics: PrometheusHandle,
    ) -> Self {
        Self {
            pool,
            redis,
            rabbit,
            config: Arc::new(config),
            metrics,
        }
    }
}
