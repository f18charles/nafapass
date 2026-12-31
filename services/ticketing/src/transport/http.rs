use axum::extract::{Request, State};
use axum::http::StatusCode;
use axum::middleware;
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::{Json, Router};
use serde_json::json;

use crate::adapters::{broker, postgres};
use crate::error::CodedError;
use crate::state::AppState;
use crate::telemetry::request_middleware;

pub fn router(state: AppState) -> Router {
    Router::new()
        .route("/health/live", get(live))
        .route("/health/ready", get(ready))
        .route("/metrics", get(metrics))
        .route("/api/v1/ticketing/health/live", get(live))
        .route("/api/v1/ticketing/health/ready", get(ready))
        .route("/api/v1/ticketing/metrics", get(metrics))
        .layer(middleware::from_fn(request_middleware))
        .with_state(state)
}

async fn live() -> Response {
    (StatusCode::OK, Json(json!({ "status": "ok" }))).into_response()
}

async fn ready(State(state): State<AppState>) -> Response {
    let db_ok = postgres::ping(&state.pool).await.is_ok();
    let broker_ok = broker::healthy(&state.rabbit).await;
    if db_ok && broker_ok {
        (StatusCode::OK, Json(json!({ "status": "ready" }))).into_response()
    } else {
        let error = CodedError::internal("service is not ready");
        let (status, body) = error.into_envelope("");
        (status, body).into_response()
    }
}

async fn metrics(State(state): State<AppState>) -> Response {
    state.metrics.render().into_response()
}

#[allow(dead_code)]
async fn not_found(_request: Request) -> Response {
    (
        StatusCode::NOT_FOUND,
        Json(json!({ "code": "ticketing.not_found" })),
    )
        .into_response()
}
