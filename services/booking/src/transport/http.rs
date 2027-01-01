use axum::body::Bytes;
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
use sha2::{Digest, Sha256};
use sqlx::FromRow;
use uuid::Uuid;

use crate::adapters::{broker, postgres, redis_holds};
use crate::app::checkout::{self, CheckoutInput, CheckoutOutcome, GuestDetails, OrderResponse};
use crate::app::place_hold::{self, PlaceHoldInput};
use crate::domain::hold::HoldItemRequest;
use crate::domain::order::OrderStatus;
use crate::error::AppError;
use crate::state::AppState;
use crate::telemetry::{request_middleware, RequestId};
use crate::transport::auth::TokenKind;
use crate::transport::rpc::{self, CapacityCheckRequest};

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
        .route("/api/v1/booking/checkout", post(checkout_handler))
        .route("/api/v1/booking/orders", get(list_my_orders_handler))
        .route("/api/v1/booking/orders/{order_id}", get(get_order_handler))
        .route("/internal/rpc/capacity-check", post(capacity_rpc_handler))
        .route("/internal/rpc/event-sales", post(event_sales_rpc_handler))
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

#[derive(Debug, Deserialize)]
struct CheckoutRequest {
    hold_token: String,
    guest: Option<GuestRequest>,
}

#[derive(Debug, Deserialize)]
struct GuestRequest {
    national_id: Option<String>,
    email: Option<String>,
    phone: Option<String>,
}

async fn checkout_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let auth = match state.auth.authenticate(&headers).await {
        Ok(auth) => auth,
        Err(error) => return error.into_envelope(&request_id.0).into_response(),
    };

    let idempotency_key = match headers
        .get("idempotency-key")
        .and_then(|value| value.to_str().ok())
        .map(str::trim)
        .filter(|value| !value.is_empty())
    {
        Some(key) => key.to_string(),
        None => {
            return AppError::with_code("booking.idempotency_key_required")
                .validation("Idempotency-Key header is required")
                .into_envelope(&request_id.0)
                .into_response()
        }
    };

    let request: CheckoutRequest = match serde_json::from_slice(&body) {
        Ok(request) => request,
        Err(error) => {
            return AppError::with_code("booking.invalid_request")
                .validation(error.to_string())
                .into_envelope(&request_id.0)
                .into_response()
        }
    };

    let guest = request.guest.map(|guest| GuestDetails {
        national_id: guest.national_id.filter(|value| !value.trim().is_empty()),
        email: guest.email.filter(|value| !value.trim().is_empty()),
        phone: guest.phone.filter(|value| !value.trim().is_empty()),
    });

    if auth.kind == TokenKind::Guest {
        if let (Some(token_phone), Some(guest_phone)) = (
            auth.phone.clone(),
            guest.as_ref().and_then(|value| value.phone.clone()),
        ) {
            if token_phone != guest_phone {
                return AppError::with_code("booking.guest_phone_mismatch")
                    .forbidden("guest token belongs to another phone")
                    .into_envelope(&request_id.0)
                    .into_response();
            }
        }
    }
    if let (Some(token_id), Some(guest_id)) = (
        auth.national_id.clone(),
        guest.as_ref().and_then(|value| value.national_id.clone()),
    ) {
        if token_id != guest_id {
            return AppError::with_code("booking.guest_id_mismatch")
                .forbidden("guest token belongs to another identity")
                .into_envelope(&request_id.0)
                .into_response();
        }
    }

    let caller_phone = if auth.phone().is_empty() {
        guest
            .as_ref()
            .and_then(|value| value.phone.clone())
            .unwrap_or_default()
    } else {
        auth.phone().to_string()
    };
    let caller_id = guest
        .as_ref()
        .and_then(|value| value.national_id.clone())
        .filter(|value| !value.is_empty())
        .unwrap_or_else(|| auth.id_number().to_string());

    let request_hash = Sha256::digest(&body).to_vec();
    let request_uuid = Uuid::parse_str(&request_id.0).ok();
    let buyer_user_id = if auth.kind == TokenKind::Session && !auth.anonymous {
        Uuid::parse_str(&auth.subject).ok()
    } else {
        None
    };
    let outcome = match checkout::checkout(
        &state,
        CheckoutInput {
            hold_token: request.hold_token,
            guest,
            idempotency_key,
            request_hash,
            request_id: request_uuid,
            caller_phone,
            caller_id,
            buyer_user_id,
        },
    )
    .await
    {
        Ok(outcome) => outcome,
        Err(error) => return error.into_envelope(&request_id.0).into_response(),
    };

    match outcome {
        CheckoutOutcome::Created(order) => (StatusCode::CREATED, Json(order)).into_response(),
        CheckoutOutcome::Replayed { status, body } => {
            let code = StatusCode::from_u16(status as u16).unwrap_or(StatusCode::CREATED);
            (code, Json(body)).into_response()
        }
    }
}

#[derive(Debug, FromRow)]
struct OrderDbRow {
    id: Uuid,
    event_id: Uuid,
    event_name: Option<String>,
    starts_at: Option<DateTime<Utc>>,
    created_at: DateTime<Utc>,
    status: String,
    total_cents: i64,
    currency_code: String,
}

#[derive(Debug, FromRow)]
struct OrderItemDbRow {
    ticket_type_id: Uuid,
    quantity: i32,
    unit_price_cents: i64,
}

async fn get_order_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    Path(order_id): Path<Uuid>,
) -> Response {
    let order = sqlx::query_as::<_, OrderDbRow>(
        "SELECT o.id, o.event_id, e.name AS event_name, e.starts_at, o.created_at, \
         o.status, o.total_cents, o.currency_code \
         FROM orders o LEFT JOIN booking_events e ON e.event_id = o.event_id WHERE o.id = $1",
    )
    .bind(order_id)
    .fetch_optional(&state.pool)
    .await;
    let order = match order {
        Ok(Some(order)) => order,
        Ok(None) => {
            return AppError::with_code("booking.order_not_found")
                .not_found("order not found")
                .into_envelope(&request_id.0)
                .into_response()
        }
        Err(error) => {
            tracing::error!(error = %error, "failed to read order");
            return crate::error::CodedError::internal("database error")
                .into_envelope(&request_id.0)
                .into_response();
        }
    };
    let status = match OrderStatus::parse(&order.status) {
        Some(status) => status,
        None => {
            return crate::error::CodedError::internal("stored order status is invalid")
                .into_envelope(&request_id.0)
                .into_response()
        }
    };
    let items = match sqlx::query_as::<_, OrderItemDbRow>(
        "SELECT ticket_type_id, quantity, unit_price_cents \
         FROM order_items WHERE order_id = $1 ORDER BY ticket_type_id",
    )
    .bind(order_id)
    .fetch_all(&state.pool)
    .await
    {
        Ok(items) => items,
        Err(error) => {
            tracing::error!(error = %error, "failed to read order items");
            return crate::error::CodedError::internal("database error")
                .into_envelope(&request_id.0)
                .into_response();
        }
    };

    let response = OrderResponse {
        id: order.id,
        event_id: Some(order.event_id),
        event_name: order.event_name,
        starts_at: order.starts_at,
        created_at: Some(order.created_at),
        status,
        total_cents: order.total_cents,
        currency_code: order.currency_code,
        items: items
            .into_iter()
            .map(|item| crate::app::checkout::OrderItemResponse {
                ticket_type_id: item.ticket_type_id,
                quantity: item.quantity,
                unit_price_cents: item.unit_price_cents,
            })
            .collect(),
    };
    (StatusCode::OK, Json(response)).into_response()
}

async fn list_my_orders_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    headers: HeaderMap,
) -> Response {
    let auth = match state.auth.authenticate(&headers).await {
        Ok(auth) => auth,
        Err(error) => return error.into_envelope(&request_id.0).into_response(),
    };
    if auth.kind != TokenKind::Session || auth.anonymous {
        return AppError::with_code("booking.unauthenticated")
            .unauthorized("session token is required")
            .into_envelope(&request_id.0)
            .into_response();
    }
    let user_id = match Uuid::parse_str(&auth.subject) {
        Ok(id) => id,
        Err(_) => {
            return AppError::with_code("booking.invalid_token")
                .unauthorized("token subject is not a user id")
                .into_envelope(&request_id.0)
                .into_response()
        }
    };
    let rows = match sqlx::query_as::<_, OrderDbRow>(
        "SELECT o.id, o.event_id, e.name AS event_name, e.starts_at, o.created_at, \
         o.status, o.total_cents, o.currency_code \
         FROM orders o LEFT JOIN booking_events e ON e.event_id = o.event_id \
         WHERE o.buyer_user_id = $1 ORDER BY o.created_at DESC",
    )
    .bind(user_id)
    .fetch_all(&state.pool)
    .await
    {
        Ok(rows) => rows,
        Err(error) => {
            tracing::error!(error = %error, "failed to list orders");
            return crate::error::CodedError::internal("database error")
                .into_envelope(&request_id.0)
                .into_response();
        }
    };
    let mut items = Vec::with_capacity(rows.len());
    for row in rows {
        let status = match OrderStatus::parse(&row.status) {
            Some(status) => status,
            None => {
                return crate::error::CodedError::internal("stored order status is invalid")
                    .into_envelope(&request_id.0)
                    .into_response()
            }
        };
        let order_items = match sqlx::query_as::<_, OrderItemDbRow>(
            "SELECT ticket_type_id, quantity, unit_price_cents \
             FROM order_items WHERE order_id = $1 ORDER BY ticket_type_id",
        )
        .bind(row.id)
        .fetch_all(&state.pool)
        .await
        {
            Ok(items) => items,
            Err(error) => {
                tracing::error!(error = %error, "failed to list order items");
                return crate::error::CodedError::internal("database error")
                    .into_envelope(&request_id.0)
                    .into_response();
            }
        };
        items.push(OrderResponse {
            id: row.id,
            event_id: Some(row.event_id),
            event_name: row.event_name,
            starts_at: row.starts_at,
            created_at: Some(row.created_at),
            status,
            total_cents: row.total_cents,
            currency_code: row.currency_code,
            items: order_items
                .into_iter()
                .map(|item| crate::app::checkout::OrderItemResponse {
                    ticket_type_id: item.ticket_type_id,
                    quantity: item.quantity,
                    unit_price_cents: item.unit_price_cents,
                })
                .collect(),
        });
    }
    (StatusCode::OK, Json(json!({ "items": items }))).into_response()
}

#[derive(Debug, Deserialize)]
struct EventSalesRequest {
    event_id: String,
    #[serde(default)]
    #[allow(dead_code)]
    request_id: String,
}

async fn event_sales_rpc_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    Json(request): Json<EventSalesRequest>,
) -> Response {
    let event_id = match Uuid::parse_str(&request.event_id) {
        Ok(id) => id,
        Err(_) => {
            return AppError::with_code("booking.invalid_request")
                .validation("invalid event_id")
                .into_envelope(&request_id.0)
                .into_response()
        }
    };
    let row: Result<(i64, i64, i64), sqlx::Error> = sqlx::query_as(
        "SELECT \
         COALESCE((SELECT SUM(oi.quantity) FROM orders o JOIN order_items oi ON oi.order_id = o.id \
           WHERE o.event_id = $1 AND o.status IN ('paid', 'refunded')), 0)::bigint, \
         COALESCE((SELECT SUM(o.total_cents) FROM orders o \
           WHERE o.event_id = $1 AND o.status IN ('paid', 'refunded')), 0)::bigint, \
         COALESCE((SELECT SUM(o.total_cents) FROM orders o \
           WHERE o.event_id = $1 AND o.status = 'refunded'), 0)::bigint",
    )
    .bind(event_id)
    .fetch_one(&state.pool)
    .await;
    let (tickets_sold, gross_cents, refunds_cents) = match row {
        Ok(values) => values,
        Err(error) => {
            tracing::error!(error = %error, "failed to read event sales");
            return crate::error::CodedError::internal("database error")
                .into_envelope(&request_id.0)
                .into_response();
        }
    };
    let net = (gross_cents - refunds_cents).max(0);
    let fees_cents = net / 10;
    (
        StatusCode::OK,
        Json(json!({
            "tickets_sold": tickets_sold,
            "gross_cents": gross_cents,
            "refunds_cents": refunds_cents,
            "fees_cents": fees_cents,
        })),
    )
        .into_response()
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

async fn capacity_rpc_handler(
    State(state): State<AppState>,
    Extension(request_id): Extension<RequestId>,
    body: Result<Json<CapacityCheckRequest>, JsonRejection>,
) -> Response {
    let Json(request) = match body {
        Ok(body) => body,
        Err(rejection) => {
            return AppError::with_code("booking.invalid_request")
                .validation(rejection.body_text())
                .into_envelope(&request_id.0)
                .into_response()
        }
    };
    match rpc::check_capacity(&state, request).await {
        Ok(response) => (StatusCode::OK, Json(response)).into_response(),
        Err(error) => error.into_envelope(&request_id.0).into_response(),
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
