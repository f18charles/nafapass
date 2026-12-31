use std::sync::Arc;

use lapin::Connection;
use metrics_exporter_prometheus::PrometheusHandle;
use redis::aio::ConnectionManager;
use sqlx::postgres::PgPool;

use crate::config::Config;
use crate::transport::auth::AuthVerifier;

#[derive(Clone)]
pub struct AppState {
    pub pool: PgPool,
    pub redis: ConnectionManager,
    pub rabbit: Arc<Connection>,
    pub config: Arc<Config>,
    pub metrics: PrometheusHandle,
    pub auth: Arc<AuthVerifier>,
}

impl AppState {
    pub fn new(
        pool: PgPool,
        redis: ConnectionManager,
        rabbit: Arc<Connection>,
        config: Config,
        metrics: PrometheusHandle,
    ) -> Self {
        let config = Arc::new(config);
        let auth = Arc::new(AuthVerifier::new(config.clone()));
        Self {
            pool,
            redis,
            rabbit,
            config,
            metrics,
            auth,
        }
    }
}
