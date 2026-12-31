use metrics::counter;
use serde_json::{json, Value};
use sqlx::{FromRow, PgPool};
use uuid::Uuid;

use crate::adapters::postgres;
use crate::adapters::redis_holds;
use crate::domain::message::EventEnvelope;
use crate::domain::order::OrderStatus;
use crate::error::{AppError, CodedError};
use crate::state::AppState;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConfirmOutcome {
    Paid,
    Rejected,
    Duplicate,
    AlreadyFinal,
}

#[derive(Debug, FromRow)]
struct OrderRow {
    id: Uuid,
    event_id: Uuid,
    status: String,
    total_cents: i64,
    hold_token: String,
    holder_phone: String,
    guest_email: String,
    version: i64,
}

#[derive(Debug, FromRow)]
struct OrderItemRow {
    ticket_type_id: Uuid,
    quantity: i32,
}

async fn load_order(pool: &PgPool, order_id: Uuid) -> Result<Option<OrderRow>, CodedError> {
    sqlx::query_as::<_, OrderRow>(
        "SELECT id, event_id, status, total_cents, hold_token, holder_phone, guest_email, version \
         FROM orders WHERE id = $1",
    )
    .bind(order_id)
    .fetch_optional(pool)
    .await
    .map_err(internal)
}

pub async fn handle_payment_succeeded(
    state: &AppState,
    message_id: Uuid,
    request_id: Option<Uuid>,
    order_id: Uuid,
) -> Result<ConfirmOutcome, CodedError> {
    confirm(
        state,
        message_id,
        request_id,
        order_id,
        "booking.payment_succeeded_consumer",
        false,
    )
    .await
}

pub async fn handle_invoice_settled(
    state: &AppState,
    message_id: Uuid,
    request_id: Option<Uuid>,
    order_id: Uuid,
    is_free: bool,
) -> Result<ConfirmOutcome, CodedError> {
    if !is_free {
        if let Some(order) = load_order(&state.pool, order_id).await? {
            if order.total_cents > 0 {
                return Ok(ConfirmOutcome::Duplicate);
            }
        }
    }
    confirm(
        state,
        message_id,
        request_id,
        order_id,
        "booking.invoice_settled_consumer",
        true,
    )
    .await
}

async fn confirm(
    state: &AppState,
    message_id: Uuid,
    request_id: Option<Uuid>,
    order_id: Uuid,
    consumer: &str,
    _invoice: bool,
) -> Result<ConfirmOutcome, CodedError> {
    let mut tx = state.pool.begin().await.map_err(internal)?;

    let inserted: Option<Uuid> = sqlx::query_scalar(
        "INSERT INTO inbox (message_id, consumer) VALUES ($1, $2) \
         ON CONFLICT (message_id) DO NOTHING RETURNING message_id",
    )
    .bind(message_id)
    .bind(consumer)
    .fetch_optional(&mut *tx)
    .await
    .map_err(internal)?;

    if inserted.is_none() {
        tx.rollback().await.map_err(internal)?;
        counter!("inbox_duplicates_total", "consumer" => consumer.to_string()).increment(1);
        return Ok(ConfirmOutcome::Duplicate);
    }

    let order = sqlx::query_as::<_, OrderRow>(
        "SELECT id, event_id, status, total_cents, hold_token, holder_phone, guest_email, version \
         FROM orders WHERE id = $1 FOR UPDATE",
    )
    .bind(order_id)
    .fetch_optional(&mut *tx)
    .await
    .map_err(internal)?;

    let order = match order {
        Some(order) => order,
        None => {
            tx.rollback().await.map_err(internal)?;
            return Err(AppError::with_code("booking.order_not_found")
                .not_found("order does not exist yet"));
        }
    };

    let status = OrderStatus::parse(&order.status)
        .ok_or_else(|| CodedError::internal(format!("unknown order status: {}", order.status)))?;
    if matches!(
        status,
        OrderStatus::Paid | OrderStatus::Rejected | OrderStatus::Refunded
    ) {
        tx.commit().await.map_err(internal)?;
        return Ok(ConfirmOutcome::AlreadyFinal);
    }

    let event_status: Option<String> =
        sqlx::query_scalar("SELECT status FROM booking_events WHERE event_id = $1")
            .bind(order.event_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(internal)?;

    let event_cancelled = event_status.as_deref() == Some("cancelled");

    let new_status = if event_cancelled {
        OrderStatus::Rejected
    } else {
        let items = sqlx::query_as::<_, OrderItemRow>(
            "SELECT ticket_type_id, quantity FROM order_items \
             WHERE order_id = $1 ORDER BY ticket_type_id",
        )
        .bind(order.id)
        .fetch_all(&mut *tx)
        .await
        .map_err(internal)?;

        sqlx::query("SAVEPOINT sale")
            .execute(&mut *tx)
            .await
            .map_err(internal)?;
        let mut sale_ok = true;
        for item in &items {
            let updated: Option<Uuid> = sqlx::query_scalar(
                "UPDATE inventory \
                 SET sold = sold + $1, version = version + 1, updated_at = now() \
                 WHERE ticket_type_id = $2 AND sold + $1 <= capacity \
                 RETURNING ticket_type_id",
            )
            .bind(item.quantity)
            .bind(item.ticket_type_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(internal)?;
            if updated.is_none() {
                sale_ok = false;
                break;
            }
        }

        if sale_ok {
            sqlx::query("RELEASE SAVEPOINT sale")
                .execute(&mut *tx)
                .await
                .map_err(internal)?;
            OrderStatus::Paid
        } else {
            sqlx::query("ROLLBACK TO SAVEPOINT sale")
                .execute(&mut *tx)
                .await
                .map_err(internal)?;
            OrderStatus::Rejected
        }
    };

    if !status.can_transition_to(new_status) {
        tx.rollback().await.map_err(internal)?;
        return Err(CodedError::internal("invalid order state transition"));
    }

    let new_version = order.version + 1;
    sqlx::query(
        "UPDATE orders SET status = $1, version = version + 1, updated_at = now() \
         WHERE id = $2",
    )
    .bind(new_status.as_str())
    .bind(order.id)
    .execute(&mut *tx)
    .await
    .map_err(internal)?;

    match new_status {
        OrderStatus::Paid => {
            let items = sqlx::query_as::<_, OrderItemRow>(
                "SELECT ticket_type_id, quantity FROM order_items \
                 WHERE order_id = $1 ORDER BY ticket_type_id",
            )
            .bind(order.id)
            .fetch_all(&mut *tx)
            .await
            .map_err(internal)?;
            let item_values: Vec<Value> = items
                .iter()
                .map(|item| {
                    json!({
                        "ticket_type_id": item.ticket_type_id,
                        "quantity": item.quantity
                    })
                })
                .collect();
            let mut recipient = serde_json::Map::new();
            if !order.guest_email.is_empty() {
                recipient.insert("email".to_string(), json!(order.guest_email));
            }
            if !order.holder_phone.is_empty() {
                recipient.insert("phone".to_string(), json!(order.holder_phone));
            }
            let envelope = EventEnvelope::new(
                "order.paid",
                order.id.to_string(),
                Some(new_version),
                request_id,
                json!({
                    "order_id": order.id,
                    "event_id": order.event_id,
                    "items": item_values,
                    "recipient": recipient
                }),
            );
            write_outbox(&mut tx, "order.paid", &envelope, request_id).await?;
            counter!("domain_order_total", "entity" => "order", "action" => "paid").increment(1);
        }
        OrderStatus::Rejected => {
            let reason = if event_cancelled {
                "event_cancelled"
            } else {
                "no_seats"
            };
            let envelope = EventEnvelope::new(
                "order.rejected",
                order.id.to_string(),
                Some(new_version),
                request_id,
                json!({ "order_id": order.id, "reason": reason }),
            );
            write_outbox(&mut tx, "order.rejected", &envelope, request_id).await?;
            counter!("domain_order_total", "entity" => "order", "action" => "rejected")
                .increment(1);
        }
        _ => {}
    }

    tx.commit().await.map_err(internal)?;

    let mut redis = state.redis.clone();
    if let Err(error) = redis_holds::release_hold(&mut redis, &order.hold_token).await {
        tracing::warn!(error = %error, "failed to release hold after payment confirmation");
    }

    Ok(if new_status == OrderStatus::Paid {
        ConfirmOutcome::Paid
    } else {
        ConfirmOutcome::Rejected
    })
}

async fn write_outbox(
    tx: &mut sqlx::Transaction<'_, sqlx::Postgres>,
    routing_key: &str,
    envelope: &EventEnvelope,
    request_id: Option<Uuid>,
) -> Result<(), CodedError> {
    let payload = serde_json::to_value(envelope).map_err(|error| {
        tracing::error!(error = %error, "failed to serialize outbox message");
        CodedError::internal("serialization error")
    })?;
    let headers = json!({ "request_id": request_id.map(|id| id.to_string()) });
    postgres::insert_outbox(tx, routing_key, &payload, &headers)
        .await
        .map_err(internal)
}

fn internal(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error during payment confirmation");
    CodedError::internal("database error")
}
