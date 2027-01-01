use axum::body::Bytes;
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::middleware;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Extension, Json, Router};
use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use serde_json::json;
use sha2::{Digest, Sha256};
use sqlx::FromRow;
use uuid::Uuid;

use crate::adapters::{broker, postgres};
use crate::app::check_in::{self, CheckInInput};
use crate::app::render_document;
use crate::domain::code;
use crate::error::{AppError, CodedError};
use crate::state::AppState;
use crate::telemetry::{request_middleware, RequestId};
use crate::transport::auth::TokenKind;

pub fn router(state: AppState) -> Router {
    Router::new()
        .route("/health/live", get(live))
        .route("/health/ready", get(ready))
        .route("/metrics", get(metrics))
        .route("/api/v1/ticketing/health/live", get(live))
        .route("/api/v1/ticketing/health/ready", get(ready))
        .route("/api/v1/ticketing/metrics", get(metrics))
        .route(
            "/api/v1/ticketing/orders/{order_id}/tickets",
            get(order_tickets_handler),
        )
        .route("/api/v1/ticketing/gates/events", get(gate_events_handler))
        .route(
            "/internal/rpc/event-checkins",
            post(event_checkins_rpc_handler),
        )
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
struct EventCheckinsRequest {
    event_id: String,
    #[serde(default)]
    #[allow(dead_code)]
    request_id: String,
}

async fn event_checkins_rpc_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    body: Bytes,
) -> Response {
    let request: EventCheckinsRequest = match serde_json::from_slice(&body) {
        Ok(request) => request,
        Err(error) => {
            let error =
                AppError::with_code("ticketing.invalid_request").validation(error.to_string());
            return error_response(error, &request_id.0);
        }
    };
    let event_id = match Uuid::parse_str(&request.event_id) {
        Ok(id) => id,
        Err(_) => {
            let error =
                AppError::with_code("ticketing.invalid_request").validation("invalid event_id");
            return error_response(error, &request_id.0);
        }
    };
    let admitted_count: i64 = sqlx::query_scalar(
        "SELECT COUNT(*)::bigint FROM tickets WHERE event_id = $1 AND status = 'used'",
    )
    .bind(event_id)
    .fetch_one(&state.pool)
    .await
    .unwrap_or(0);
    let denied_count: i64 = sqlx::query_scalar(
        "SELECT COUNT(*)::bigint FROM check_ins \
         WHERE event_id = $1 AND result IN ('already_used', 'invalid', 'void')",
    )
    .bind(event_id)
    .fetch_one(&state.pool)
    .await
    .unwrap_or(0);
    (
        StatusCode::OK,
        Json(serde_json::json!({
            "admitted_count": admitted_count,
            "denied_count": denied_count,
        })),
    )
        .into_response()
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

#[derive(Debug, FromRow)]
struct OrderTicketsRow {
    event_id: Uuid,
    status: String,
    buyer_user_id: Option<Uuid>,
    recipient_phone: String,
    event_name: Option<String>,
    venue_name: Option<String>,
    starts_at: Option<DateTime<Utc>>,
    ends_at: Option<DateTime<Utc>>,
}

#[derive(Debug, FromRow)]
struct TicketListRow {
    ticket_id: Uuid,
    ticket_type_id: Uuid,
    seat_no: i32,
    code: String,
    status: String,
    used_at: Option<DateTime<Utc>>,
}

#[derive(Debug, Serialize)]
struct TicketListItem {
    id: Uuid,
    ticket_type_id: Uuid,
    seat_no: i32,
    code: String,
    status: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    used_at: Option<DateTime<Utc>>,
    position: usize,
}

#[derive(Debug, Serialize)]
struct OrderTicketsResponse {
    order_id: Uuid,
    event_id: Uuid,
    event_name: String,
    venue_name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    starts_at: Option<DateTime<Utc>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    ends_at: Option<DateTime<Utc>>,
    ticket_count: i64,
    issued_count: usize,
    status: String,
    tickets: Vec<TicketListItem>,
}

async fn order_tickets_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    Path(order_id): Path<String>,
    Query(query): Query<TicketQuery>,
    headers: HeaderMap,
) -> Response {
    let order_id = match Uuid::parse_str(&order_id) {
        Ok(id) => id,
        Err(_) => {
            let error = AppError::with_code("ticketing.invalid_request")
                .validation("order_id must be a UUID");
            return error_response(error, &request_id.0);
        }
    };

    let mut signed_link = false;
    let mut auth = None;
    if let Some(token) = query.token.as_deref() {
        let Some(secret) = state.config.ticket_hmac_secret.as_deref() else {
            let error = AppError::with_code("ticketing.forbidden")
                .forbidden("buyer link signing is not configured");
            return error_response(error, &request_id.0);
        };
        if !render_document::verify_order_token(order_id, token, secret, Utc::now().timestamp()) {
            let error = AppError::with_code("ticketing.invalid_ticket_token")
                .forbidden("invalid or expired buyer link token");
            return error_response(error, &request_id.0);
        }
        signed_link = true;
    } else {
        match state.auth.authenticate(&headers).await {
            Ok(context) => auth = Some(context),
            Err(error) => return error_response(error, &request_id.0),
        }
    }

    let order = sqlx::query_as::<_, OrderTicketsRow>(
        "SELECT o.event_id, o.status, o.buyer_user_id, o.recipient_phone, \
         e.name AS event_name, e.venue_name, e.starts_at, e.ends_at \
         FROM orders o LEFT JOIN events e ON e.event_id = o.event_id \
         WHERE o.order_id = $1",
    )
    .bind(order_id)
    .fetch_optional(&state.pool)
    .await;
    let order = match order {
        Ok(order) => order,
        Err(error) => {
            tracing::error!(error = %error, "failed to load order tickets");
            return error_response(CodedError::internal("database error"), &request_id.0);
        }
    };

    let Some(order) = order else {
        if signed_link {
            return (
                StatusCode::OK,
                Json(OrderTicketsResponse {
                    order_id,
                    event_id: Uuid::nil(),
                    event_name: String::new(),
                    venue_name: String::new(),
                    starts_at: None,
                    ends_at: None,
                    ticket_count: 0,
                    issued_count: 0,
                    status: "issuing".to_string(),
                    tickets: Vec::new(),
                }),
            )
                .into_response();
        }
        let error = AppError::with_code("ticketing.order_not_found").not_found("order not found");
        return error_response(error, &request_id.0);
    };

    if !signed_link {
        let context = auth.expect("authenticated when no signed link");
        let allowed = if context.anonymous {
            true
        } else {
            let phone_matches = !context.phone().is_empty()
                && !order.recipient_phone.is_empty()
                && context.phone() == order.recipient_phone;
            let user_matches = context.kind == TokenKind::Session
                && Uuid::parse_str(&context.subject)
                    .ok()
                    .map(|id| Some(id) == order.buyer_user_id)
                    .unwrap_or(false);
            if context.kind == TokenKind::Guest {
                phone_matches
            } else {
                phone_matches || user_matches
            }
        };
        if !allowed {
            let error = AppError::with_code("ticketing.forbidden")
                .forbidden("token does not belong to this order");
            return error_response(error, &request_id.0);
        }
    }

    let rows = sqlx::query_as::<_, TicketListRow>(
        "SELECT ticket_id, ticket_type_id, seat_no, code, status, used_at \
         FROM tickets WHERE order_id = $1 ORDER BY ticket_type_id, seat_no",
    )
    .bind(order_id)
    .fetch_all(&state.pool)
    .await;
    let rows = match rows {
        Ok(rows) => rows,
        Err(error) => {
            tracing::error!(error = %error, "failed to load tickets");
            return error_response(CodedError::internal("database error"), &request_id.0);
        }
    };
    let ticket_count: i64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(quantity), 0)::bigint FROM order_items WHERE order_id = $1",
    )
    .bind(order_id)
    .fetch_one(&state.pool)
    .await
    .unwrap_or(rows.len() as i64);

    let issued_count = rows.len();
    let all_void = !rows.is_empty() && rows.iter().all(|row| row.status == "void");
    let status = if order.status == "cancelled" || all_void {
        "void"
    } else if rows.is_empty() {
        "issuing"
    } else {
        "issued"
    };
    let tickets = rows
        .into_iter()
        .enumerate()
        .map(|(index, row)| TicketListItem {
            id: row.ticket_id,
            ticket_type_id: row.ticket_type_id,
            seat_no: row.seat_no,
            code: row.code,
            status: row.status,
            used_at: row.used_at,
            position: index + 1,
        })
        .collect();

    (
        StatusCode::OK,
        Json(OrderTicketsResponse {
            order_id,
            event_id: order.event_id,
            event_name: order.event_name.unwrap_or_default(),
            venue_name: order.venue_name.unwrap_or_default(),
            starts_at: order.starts_at,
            ends_at: order.ends_at,
            ticket_count,
            issued_count,
            status: status.to_string(),
            tickets,
        }),
    )
        .into_response()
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

#[derive(Debug, FromRow)]
struct GateEventRow {
    event_id: Uuid,
    name: String,
    venue_name: String,
    starts_at: Option<DateTime<Utc>>,
    ends_at: Option<DateTime<Utc>>,
    status: String,
}

#[derive(Debug, Serialize)]
struct GateEventItem {
    event_id: Uuid,
    name: String,
    venue_name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    starts_at: Option<DateTime<Utc>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    ends_at: Option<DateTime<Utc>>,
    status: String,
}

async fn gate_events_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    headers: HeaderMap,
) -> Response {
    let auth = match state.auth.authenticate(&headers).await {
        Ok(auth) => auth,
        Err(error) => return error_response(error, &request_id.0),
    };
    let staff_id = match staff_id_from_subject(&auth.subject) {
        Ok(staff_id) => staff_id,
        Err(error) => return error_response(error, &request_id.0),
    };
    let rows = sqlx::query_as::<_, GateEventRow>(
        "SELECT e.event_id, e.name, e.venue_name, e.starts_at, e.ends_at, e.status \
         FROM events e JOIN event_staff s ON s.event_id = e.event_id \
         WHERE s.user_id = $1 ORDER BY e.starts_at NULLS LAST, e.event_id",
    )
    .bind(staff_id)
    .fetch_all(&state.pool)
    .await;
    let rows = match rows {
        Ok(rows) => rows,
        Err(error) => {
            tracing::error!(error = %error, "failed to list gate events");
            return error_response(CodedError::internal("database error"), &request_id.0);
        }
    };
    let items: Vec<GateEventItem> = rows
        .into_iter()
        .map(|row| GateEventItem {
            event_id: row.event_id,
            name: row.name,
            venue_name: row.venue_name,
            starts_at: row.starts_at,
            ends_at: row.ends_at,
            status: row.status,
        })
        .collect();
    (StatusCode::OK, Json(json!({ "items": items }))).into_response()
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
