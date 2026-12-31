use axum::body::Bytes;
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::middleware;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Extension, Json, Router};
use serde::Deserialize;
use serde_json::json;
use sha2::{Digest, Sha256};
use uuid::Uuid;

use crate::adapters::{broker, postgres};
use crate::app::check_in::{self, CheckInInput};
use crate::app::render_document;
use crate::domain::code;
use crate::error::{AppError, CodedError};
use crate::state::AppState;
use crate::telemetry::{request_middleware, RequestId};

pub fn router(state: AppState) -> Router {
    Router::new()
        .route("/health/live", get(live))
        .route("/health/ready", get(ready))
        .route("/metrics", get(metrics))
        .route("/api/v1/ticketing/health/live", get(live))
        .route("/api/v1/ticketing/health/ready", get(ready))
        .route("/api/v1/ticketing/metrics", get(metrics))
        .route(
            "/api/v1/ticketing/tickets/{ticket_id}",
            get(get_ticket_handler),
        )
        .route("/api/v1/ticketing/check-in", post(check_in_handler))
        .route(
            "/api/v1/ticketing/gates/dashboard",
            get(gate_dashboard_handler),
        )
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

fn error_response(error: CodedError, request_id: &str) -> Response {
    let (status, body) = error.into_envelope(request_id);
    (status, body).into_response()
}

fn staff_id_from_subject(subject: &str) -> Result<Uuid, CodedError> {
    Uuid::parse_str(subject).map_err(|_| {
        AppError::with_code("ticketing.invalid_token")
            .unauthorized("token subject is not a user id")
    })
}

fn client_ip(headers: &HeaderMap) -> String {
    headers
        .get("x-forwarded-for")
        .and_then(|value| value.to_str().ok())
        .and_then(|value| value.split(',').next())
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .or_else(|| {
            headers
                .get("x-real-ip")
                .and_then(|value| value.to_str().ok())
                .map(str::trim)
                .filter(|value| !value.is_empty())
        })
        .unwrap_or("")
        .to_string()
}

fn request_hash(event_id: Uuid, code: &str) -> Vec<u8> {
    let normalized = code::normalize(code);
    let mut hasher = Sha256::new();
    hasher.update(event_id.as_bytes());
    hasher.update(b":");
    hasher.update(normalized.as_bytes());
    hasher.finalize().to_vec()
}

#[derive(Debug, Deserialize)]
struct CheckInRequest {
    code: String,
    event_id: Uuid,
}

async fn check_in_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let auth = match state.auth.authenticate(&headers).await {
        Ok(auth) => auth,
        Err(error) => return error_response(error, &request_id.0),
    };
    let idempotency_key = match headers
        .get("idempotency-key")
        .and_then(|value| value.to_str().ok())
        .map(str::trim)
        .filter(|value| !value.is_empty())
    {
        Some(key) => key.to_string(),
        None => {
            let error = AppError::with_code("ticketing.idempotency_key_required")
                .validation("Idempotency-Key header is required");
            return error_response(error, &request_id.0);
        }
    };
    let request: CheckInRequest = match serde_json::from_slice(&body) {
        Ok(request) => request,
        Err(error) => {
            let error =
                AppError::with_code("ticketing.invalid_request").validation(error.to_string());
            return error_response(error, &request_id.0);
        }
    };
    let staff_id = match staff_id_from_subject(&auth.subject) {
        Ok(staff_id) => staff_id,
        Err(error) => return error_response(error, &request_id.0),
    };
    let hash = request_hash(request.event_id, &request.code);
    match check_in::check_in(
        &state,
        CheckInInput {
            code: request.code,
            event_id: request.event_id,
            idempotency_key,
            request_hash: hash,
            staff_id,
            client_ip: client_ip(&headers),
        },
    )
    .await
    {
        Ok(response) => (StatusCode::OK, Json(response)).into_response(),
        Err(error) => error_response(error, &request_id.0),
    }
}

#[derive(Debug, Deserialize)]
struct TicketQuery {
    token: Option<String>,
}

async fn get_ticket_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    Path(ticket_id): Path<String>,
    Query(query): Query<TicketQuery>,
    headers: HeaderMap,
) -> Response {
    let ticket_id = match Uuid::parse_str(&ticket_id) {
        Ok(id) => id,
        Err(_) => {
            let error = AppError::with_code("ticketing.invalid_request")
                .validation("ticket_id must be a UUID");
            return error_response(error, &request_id.0);
        }
    };
    let document = match render_document::load(&state, ticket_id).await {
        Ok(document) => document,
        Err(error) => return error_response(error, &request_id.0),
    };
    if headers.contains_key(header::AUTHORIZATION) {
        let auth = match state.auth.authenticate(&headers).await {
            Ok(auth) => auth,
            Err(error) => return error_response(error, &request_id.0),
        };
        let staff_id = match staff_id_from_subject(&auth.subject) {
            Ok(staff_id) => staff_id,
            Err(error) => return error_response(error, &request_id.0),
        };
        match check_in::is_assigned(&state, staff_id, document.event_id).await {
            Ok(true) => {}
            Ok(false) => {
                let error = AppError::with_code("ticketing.forbidden")
                    .forbidden("staff member is not assigned to this event");
                return error_response(error, &request_id.0);
            }
            Err(error) => return error_response(error, &request_id.0),
        }
    } else {
        let Some(token) = query.token.as_deref() else {
            let error = AppError::with_code("ticketing.unauthenticated")
                .unauthorized("missing staff token or buyer link token");
            return error_response(error, &request_id.0);
        };
        let Some(secret) = state.config.ticket_hmac_secret.as_deref() else {
            let error = AppError::with_code("ticketing.forbidden")
                .forbidden("buyer link signing is not configured");
            return error_response(error, &request_id.0);
        };
        if !render_document::verify_ticket_token(ticket_id, token, secret) {
            let error = AppError::with_code("ticketing.invalid_ticket_token")
                .forbidden("invalid or expired buyer link token");
            return error_response(error, &request_id.0);
        }
    }
    match document.render_html() {
        Ok(html) => (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "text/html; charset=utf-8")],
            html,
        )
            .into_response(),
        Err(error) => error_response(error, &request_id.0),
    }
}

#[derive(Debug, Deserialize)]
struct DashboardQuery {
    event_id: Uuid,
}

async fn gate_dashboard_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    headers: HeaderMap,
    Query(query): Query<DashboardQuery>,
) -> Response {
    let auth = match state.auth.authenticate(&headers).await {
        Ok(auth) => auth,
        Err(error) => return error_response(error, &request_id.0),
    };
    let staff_id = match staff_id_from_subject(&auth.subject) {
        Ok(staff_id) => staff_id,
        Err(error) => return error_response(error, &request_id.0),
    };
    match check_in::gate_dashboard(&state, staff_id, query.event_id).await {
        Ok(dashboard) => (StatusCode::OK, Json(dashboard)).into_response(),
        Err(error) => error_response(error, &request_id.0),
    }
}
