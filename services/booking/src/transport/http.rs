use axum::extract::State;
use axum::http::{header, StatusCode};
use axum::middleware;
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::{Json, Router};
use serde_json::json;

use crate::adapters::{broker, postgres, redis_holds};
use crate::state::AppState;
use crate::telemetry::request_middleware;

pub fn router(state: AppState) -> Router {
    Router::new()
        .route("/health/live", get(live))
        .route("/health/ready", get(ready))
        .route("/metrics", get(metrics))
        .route("/api/v1/booking/health/live", get(live))
        .route("/api/v1/booking/health/ready", get(ready))
        .route("/api/v1/booking/metrics", get(metrics))
        .layer(middleware::from_fn(request_middleware))
        .with_state(state)
}

async fn live() -> Json<serde_json::Value> {
    Json(json!({ "status": "ok" }))
}

async fn ready(State(state): State<AppState>) -> Response {
    let pg_ok = postgres::ping(&state.pool).await.is_ok();
    let mut redis = state.redis.clone();
    let redis_ok = redis_holds::ping(&mut redis).await.is_ok();
    let rabbit_ok = broker::healthy(&state.rabbit).await;

    if pg_ok && redis_ok && rabbit_ok {
        (StatusCode::OK, Json(json!({ "status": "ok" }))).into_response()
    } else {
        (
            StatusCode::SERVICE_UNAVAILABLE,
            Json(json!({
                "status": "unavailable",
                "postgres": pg_ok,
                "redis": redis_ok,
                "rabbitmq": rabbit_ok
            })),
        )
            .into_response()
    }
}

async fn metrics(State(state): State<AppState>) -> Response {
    let body = state.metrics.render();
    (
        StatusCode::OK,
        [(header::CONTENT_TYPE, "text/plain; version=0.0.4")],
        body,
    )
        .into_response()
}
