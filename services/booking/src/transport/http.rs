use axum::extract::rejection::JsonRejection;
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::middleware;
use axum::response::{IntoResponse, Response};
use axum::routing::{delete, get, post};
use axum::{Extension, Json, Router};
use chrono::{DateTime, SecondsFormat, Utc};
use serde::{Deserialize, Serialize};
use serde_json::json;
use uuid::Uuid;

use crate::adapters::{broker, postgres, redis_holds};
use crate::app::place_hold::{self, PlaceHoldInput};
use crate::domain::hold::HoldItemRequest;
use crate::error::AppError;
use crate::state::AppState;
use crate::telemetry::{request_middleware, RequestId};

pub fn router(state: AppState) -> Router {
    Router::new()
        .route("/health/live", get(live))
        .route("/health/ready", get(ready))
        .route("/metrics", get(metrics))
        .route("/api/v1/booking/health/live", get(live))
        .route("/api/v1/booking/health/ready", get(ready))
        .route("/api/v1/booking/metrics", get(metrics))
        .route("/api/v1/booking/holds", post(place_hold_handler))
        .route(
            "/api/v1/booking/holds/{hold_token}",
            delete(release_hold_handler),
        )
        .layer(middleware::from_fn(request_middleware))
        .with_state(state)
}

#[derive(Debug, Deserialize)]
struct HoldRequest {
    event_id: Uuid,
    items: Vec<HoldItemRequest>,
}

#[derive(Debug, Serialize)]
struct HoldResponse {
    hold_token: String,
    expires_at: String,
    items: Vec<HoldResponseItem>,
}

#[derive(Debug, Serialize)]
struct HoldResponseItem {
    ticket_type_id: Uuid,
    quantity: i32,
    unit_price_cents: i64,
}

async fn place_hold_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    headers: HeaderMap,
    body: Result<Json<HoldRequest>, JsonRejection>,
) -> Response {
    let auth = match state.auth.authenticate(&headers).await {
        Ok(auth) => auth,
        Err(error) => return error.into_envelope(&request_id.0).into_response(),
    };
    let Json(body) = match body {
        Ok(body) => body,
        Err(rejection) => {
            return AppError::with_code("booking.invalid_request")
                .validation(rejection.body_text())
                .into_envelope(&request_id.0)
                .into_response()
        }
    };

    let result = match place_hold::place_hold(
        &state,
        &auth,
        PlaceHoldInput {
            event_id: body.event_id,
            items: body.items,
        },
    )
    .await
    {
        Ok(result) => result,
        Err(error) => return error.into_envelope(&request_id.0).into_response(),
    };

    let expires_at = DateTime::<Utc>::from_timestamp(result.expires_at, 0)
        .unwrap_or_else(Utc::now)
        .to_rfc3339_opts(SecondsFormat::Secs, true);
    let response = HoldResponse {
        hold_token: result.hold_token,
        expires_at,
        items: result
            .items
            .into_iter()
            .map(|item| HoldResponseItem {
                ticket_type_id: item.ticket_type_id,
                quantity: item.quantity,
                unit_price_cents: item.unit_price_cents,
            })
            .collect(),
    };
    (StatusCode::CREATED, Json(response)).into_response()
}

async fn release_hold_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    Path(hold_token): Path<String>,
) -> Response {
    let mut redis = state.redis.clone();
    match redis_holds::release_hold(&mut redis, &hold_token).await {
        Ok(_) => StatusCode::NO_CONTENT.into_response(),
        Err(error) => {
            tracing::warn!(error = %error, "Redis release failed");
            AppError::with_code("booking.holds_unavailable")
                .unavailable("seat holds are temporarily unavailable")
                .into_envelope(&request_id.0)
                .into_response()
        }
    }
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
