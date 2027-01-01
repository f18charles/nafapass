use chrono::{Duration, Utc};
use metrics::counter;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sqlx::{FromRow, PgPool};
use uuid::Uuid;

use crate::adapters::postgres;
use crate::adapters::redis_holds::{self, ClaimOutcome};
use crate::domain::hold::{summarize_items, StoredHold};
use crate::domain::holder_id::HolderIdCrypto;
use crate::domain::message::EventEnvelope;
use crate::domain::order::OrderStatus;
use crate::error::{AppError, CodedError};
use crate::state::AppState;

pub const CHECKOUT_ENDPOINT: &str = "POST /api/v1/booking/checkout";

#[derive(Debug, Clone)]
pub struct GuestDetails {
    pub national_id: Option<String>,
    pub email: Option<String>,
    pub phone: Option<String>,
}

#[derive(Debug, Clone)]
pub struct CheckoutInput {
    pub hold_token: String,
    pub guest: Option<GuestDetails>,
    pub idempotency_key: String,
    pub request_hash: Vec<u8>,
    pub request_id: Option<Uuid>,
    pub caller_phone: String,
    pub caller_id: String,
    pub buyer_user_id: Option<Uuid>,
}

#[derive(Debug, Serialize, Deserialize, Clone, PartialEq, Eq)]
pub struct OrderItemResponse {
    pub ticket_type_id: Uuid,
    pub quantity: i32,
    pub unit_price_cents: i64,
}

#[derive(Debug, Serialize, Deserialize, Clone, PartialEq, Eq)]
pub struct OrderResponse {
    pub id: Uuid,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub event_id: Option<Uuid>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub event_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub starts_at: Option<chrono::DateTime<Utc>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub created_at: Option<chrono::DateTime<Utc>>,
    pub status: OrderStatus,
    pub total_cents: i64,
    pub currency_code: String,
    pub items: Vec<OrderItemResponse>,
}

#[derive(Debug, Clone)]
pub enum CheckoutOutcome {
    Created(OrderResponse),
    Replayed { status: i32, body: Value },
}

#[derive(Debug, FromRow)]
struct IdemRow {
    endpoint: String,
    request_hash: Vec<u8>,
    response_code: Option<i32>,
    response_body: Option<Value>,
}

#[derive(Debug, FromRow)]
struct EventRow {
    status: String,
    is_free: bool,
    per_id_limit: Option<i32>,
}

pub async fn checkout(
    state: &AppState,
    input: CheckoutInput,
) -> Result<CheckoutOutcome, CodedError> {
    if let Some(row) = load_idempotency(&state.pool, &input.idempotency_key).await? {
        return replay(row, &input.request_hash);
    }

    let order_id = Uuid::new_v4();
    let mut tx = state.pool.begin().await.map_err(internal)?;
    sqlx::query("SELECT pg_advisory_xact_lock(hashtext($1))")
        .bind(&input.idempotency_key)
        .execute(&mut *tx)
        .await
        .map_err(internal)?;

    if let Some(row) = load_idempotency_tx(&mut tx, &input.idempotency_key).await? {
        let outcome = replay(row, &input.request_hash)?;
        tx.rollback().await.map_err(internal)?;
        return Ok(outcome);
    }

    let crypto = HolderIdCrypto::new(state.config.holder_id_key);
    let caller_id_hash = crypto.hash_hex(&input.caller_id);
    let mut redis = state.redis.clone();
    let claim = redis_holds::claim_hold(
        &mut redis,
        &input.hold_token,
        Utc::now().timestamp(),
        &input.caller_phone,
        &caller_id_hash,
        order_id,
    )
    .await
    .map_err(|error| {
        tracing::warn!(error = %error, "Redis claim failed");
        AppError::with_code("booking.holds_unavailable")
            .unavailable("seat holds are temporarily unavailable")
    })?;

    let hold = match claim {
        ClaimOutcome::Claimed(hold) => hold,
        ClaimOutcome::NotFound | ClaimOutcome::Expired => {
            tx.rollback().await.map_err(internal)?;
            return Err(AppError::with_code("booking.hold_expired")
                .conflict("hold is expired or no longer exists"));
        }
        ClaimOutcome::AlreadyClaimed => {
            tx.rollback().await.map_err(internal)?;
            return Err(AppError::with_code("booking.hold_already_used")
                .conflict("hold was already used for checkout"));
        }
        ClaimOutcome::OwnerMismatch => {
            tx.rollback().await.map_err(internal)?;
            return Err(AppError::with_code("booking.hold_not_owned")
                .forbidden("hold belongs to another caller"));
        }
    };

    let event = sqlx::query_as::<_, EventRow>(
        "SELECT status, is_free, per_id_limit FROM booking_events WHERE event_id = $1",
    )
    .bind(hold.event_id)
    .fetch_optional(&mut *tx)
    .await
    .map_err(|error| {
        tracing::error!(error = %error, "failed to read event during checkout");
        CodedError::internal("database error")
    })?;

    if let Some(event) = &event {
        if event.status == "cancelled" || event.status == "completed" {
            let _ = redis_holds::unclaim_hold(&mut redis, &input.hold_token, order_id).await;
            tx.rollback().await.map_err(internal)?;
            return Err(
                AppError::with_code("booking.event_unavailable").conflict("event is not on sale")
            );
        }
    }

    let per_id_limit = event
        .as_ref()
        .and_then(|row| row.per_id_limit)
        .unwrap_or(4)
        .max(1);
    let hold_quantity: i64 = hold
        .items
        .iter()
        .map(|item| i64::from(item.quantity))
        .sum();
    let existing_quantity: i64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(oi.quantity), 0)::bigint \
         FROM orders o JOIN order_items oi ON oi.order_id = o.id \
         WHERE o.event_id = $1 AND o.holder_id_hash = $2 AND o.id <> $3 \
           AND (o.status = 'paid' OR (o.status = 'pending' AND o.expires_at > now()))",
    )
    .bind(hold.event_id)
    .bind(&hold.id_hash)
    .bind(order_id)
    .fetch_one(&mut *tx)
    .await
    .map_err(|error| {
        tracing::error!(error = %error, "failed to read per-ID order quantity");
        CodedError::internal("database error")
    })?;
    if existing_quantity + hold_quantity > i64::from(per_id_limit) {
        let _ = redis_holds::unclaim_hold(&mut redis, &input.hold_token, order_id).await;
        tx.rollback().await.map_err(internal)?;
        return Err(AppError::with_code("booking.id_limit_reached")
            .conflict("ticket limit for this ID has been reached"));
    }

    let (total_cents, currency_code) = summarize_items(&hold.items);
    let is_free = total_cents == 0 || event.as_ref().map(|row| row.is_free).unwrap_or(false);
    let guest_email = input
        .guest
        .as_ref()
        .and_then(|guest| guest.email.clone())
        .unwrap_or_default();
    let holder_phone = if input.caller_phone.is_empty() {
        hold.phone.clone()
    } else {
        input.caller_phone.clone()
    };
    let holder_id = input.caller_id.clone();
    let holder_id_encrypted = crypto
        .encrypt(&holder_id)
        .map_err(|_| CodedError::internal("holder id encryption failed"))?;
    let holder_id_hash = crypto.hash(&holder_id);

    let idempotency_expires_at = Utc::now() + Duration::hours(state.config.idempotency_ttl_hours);
    let order = match persist_order(
        &mut tx,
        &input,
        order_id,
        &hold,
        1,
        is_free,
        &guest_email,
        &holder_phone,
        &holder_id_encrypted,
        &holder_id_hash,
        input.buyer_user_id,
        total_cents,
        &currency_code,
        idempotency_expires_at,
    )
    .await
    {
        Ok(order) => order,
        Err(error) => {
            let _ = tx.rollback().await;
            let _ = redis_holds::unclaim_hold(&mut redis, &input.hold_token, order_id).await;
            return Err(error);
        }
    };

    if let Err(error) = tx.commit().await {
        let _ = redis_holds::unclaim_hold(&mut redis, &input.hold_token, order_id).await;
        tracing::error!(error = %error, "checkout commit failed");
        return Err(CodedError::internal("database error"));
    }

    if is_free {
        if let Err(error) = redis_holds::release_hold(&mut redis, &input.hold_token).await {
            tracing::warn!(error = %error, "failed to release hold after free order fulfilment");
        }
    }
    counter!("domain_order_total", "entity" => "order", "action" => "created").increment(1);
    Ok(CheckoutOutcome::Created(order))
}

#[allow(clippy::too_many_arguments)]
async fn persist_order(
    tx: &mut sqlx::Transaction<'_, sqlx::Postgres>,
    input: &CheckoutInput,
    order_id: Uuid,
    hold: &StoredHold,
    aggregate_version: i64,
    is_free: bool,
    guest_email: &str,
    holder_phone: &str,
    holder_id_encrypted: &[u8],
    holder_id_hash: &[u8],
    buyer_user_id: Option<Uuid>,
    total_cents: i64,
    currency_code: &str,
    idempotency_expires_at: chrono::DateTime<Utc>,
) -> Result<OrderResponse, CodedError> {
    let initial_status = if is_free { "paid" } else { "pending" };
    sqlx::query(
        "INSERT INTO orders (id, event_id, status, total_cents, currency_code, hold_token, \
         holder_phone, holder_id_encrypted, holder_id_hash, buyer_user_id, guest_email, idempotency_key, expires_at) \
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)",
    )
    .bind(order_id)
    .bind(hold.event_id)
    .bind(initial_status)
    .bind(total_cents)
    .bind(currency_code)
    .bind(&input.hold_token)
    .bind(holder_phone)
    .bind(holder_id_encrypted)
    .bind(holder_id_hash)
    .bind(buyer_user_id)
    .bind(guest_email)
    .bind(&input.idempotency_key)
    .bind(chrono::DateTime::<Utc>::from_timestamp(hold.expires_at, 0).unwrap_or_else(Utc::now))
    .execute(&mut **tx)
    .await
    .map_err(internal)?;

    let mut items = Vec::with_capacity(hold.items.len());
    for item in &hold.items {
        sqlx::query(
            "INSERT INTO order_items (order_id, ticket_type_id, quantity, unit_price_cents) \
             VALUES ($1, $2, $3, $4)",
        )
        .bind(order_id)
        .bind(item.ticket_type_id)
        .bind(item.quantity)
        .bind(item.unit_price_cents)
        .execute(&mut **tx)
        .await
        .map_err(internal)?;
        items.push(OrderItemResponse {
            ticket_type_id: item.ticket_type_id,
            quantity: item.quantity,
            unit_price_cents: item.unit_price_cents,
        });
    }

    let order = OrderResponse {
        id: order_id,
        event_id: Some(hold.event_id),
        event_name: None,
        starts_at: None,
        created_at: Some(Utc::now()),
        status: if is_free {
            OrderStatus::Paid
        } else {
            OrderStatus::Pending
        },
        total_cents,
        currency_code: currency_code.to_string(),
        items,
    };

    let headers = json!({ "request_id": input.request_id.map(|id| id.to_string()) });
    if is_free {
        for item in &order.items {
            let updated: Option<Uuid> = sqlx::query_scalar(
                "UPDATE inventory \
                 SET sold = sold + $1, version = version + 1, updated_at = now() \
                 WHERE ticket_type_id = $2 AND sold + $1 <= capacity \
                 RETURNING ticket_type_id",
            )
            .bind(item.quantity)
            .bind(item.ticket_type_id)
            .fetch_optional(&mut **tx)
            .await
            .map_err(internal)?;
            if updated.is_none() {
                return Err(AppError::with_code("booking.sold_out")
                    .conflict("tickets are no longer available"));
            }
        }
        let item_values: Vec<Value> = order
            .items
            .iter()
            .map(|item| {
                json!({
                    "ticket_type_id": item.ticket_type_id,
                    "quantity": item.quantity
                })
            })
            .collect();
        let mut recipient = serde_json::Map::new();
        if !guest_email.is_empty() {
            recipient.insert("email".to_string(), json!(guest_email));
        }
        if !holder_phone.is_empty() {
            recipient.insert("phone".to_string(), json!(holder_phone));
        }
        let mut paid_data = json!({
            "order_id": order_id,
            "event_id": hold.event_id,
            "items": item_values,
            "recipient": recipient,
        });
        if let Some(buyer_user_id) = input.buyer_user_id {
            paid_data["buyer_user_id"] = json!(buyer_user_id);
        }
        let envelope = EventEnvelope::new(
            "order.paid",
            order_id.to_string(),
            Some(aggregate_version),
            input.request_id,
            paid_data,
        );
        postgres::insert_outbox(
            tx,
            "order.paid",
            &serde_json::to_value(&envelope).map_err(|error| {
                tracing::error!(error = %error, "failed to serialize order.paid");
                CodedError::internal("serialization error")
            })?,
            &headers,
        )
        .await
        .map_err(internal)?;
        counter!("domain_order_total", "entity" => "order", "action" => "paid").increment(1);
    } else {
        let envelope = EventEnvelope::new(
            "order.created",
            order_id.to_string(),
            Some(aggregate_version),
            input.request_id,
            json!({
                "order_id": order_id,
                "event_id": hold.event_id,
                "total_cents": total_cents,
                "currency_code": currency_code,
                "is_free": is_free,
            }),
        );
        postgres::insert_outbox(
            tx,
            "order.created",
            &serde_json::to_value(&envelope).map_err(|error| {
                tracing::error!(error = %error, "failed to serialize order.created");
                CodedError::internal("serialization error")
            })?,
            &headers,
        )
        .await
        .map_err(internal)?;
    }

    let response_body = serde_json::to_value(&order).map_err(|error| {
        tracing::error!(error = %error, "failed to serialize order response");
        CodedError::internal("serialization error")
    })?;
    sqlx::query(
        "INSERT INTO idempotency_keys \
         (key, endpoint, request_hash, response_code, response_body, expires_at) \
         VALUES ($1, $2, $3, $4, $5, $6)",
    )
    .bind(&input.idempotency_key)
    .bind(CHECKOUT_ENDPOINT)
    .bind(&input.request_hash)
    .bind(201_i32)
    .bind(sqlx::types::Json(response_body))
    .bind(idempotency_expires_at)
    .execute(&mut **tx)
    .await
    .map_err(internal)?;

    Ok(order)
}

async fn load_idempotency(pool: &PgPool, key: &str) -> Result<Option<IdemRow>, CodedError> {
    sqlx::query_as::<_, IdemRow>(
        "SELECT endpoint, request_hash, response_code, response_body \
         FROM idempotency_keys WHERE key = $1",
    )
    .bind(key)
    .fetch_optional(pool)
    .await
    .map_err(internal)
}

async fn load_idempotency_tx(
    tx: &mut sqlx::Transaction<'_, sqlx::Postgres>,
    key: &str,
) -> Result<Option<IdemRow>, CodedError> {
    sqlx::query_as::<_, IdemRow>(
        "SELECT endpoint, request_hash, response_code, response_body \
         FROM idempotency_keys WHERE key = $1",
    )
    .bind(key)
    .fetch_optional(&mut **tx)
    .await
    .map_err(internal)
}

fn replay(row: IdemRow, request_hash: &[u8]) -> Result<CheckoutOutcome, CodedError> {
    if row.endpoint != CHECKOUT_ENDPOINT || row.request_hash != request_hash {
        return Err(AppError::with_code("idempotency.key_mismatch")
            .conflict("idempotency key was used with a different request"));
    }
    match (row.response_code, row.response_body) {
        (Some(status), Some(body)) => Ok(CheckoutOutcome::Replayed { status, body }),
        _ => Err(CodedError::internal("idempotency response is incomplete")),
    }
}

fn internal(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error during checkout");
    CodedError::internal("database error")
}
