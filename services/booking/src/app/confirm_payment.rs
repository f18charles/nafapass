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
    holder_id_hash: Vec<u8>,
    expired_by_time: bool,
}

#[derive(Debug, FromRow)]
struct OrderItemRow {
    ticket_type_id: Uuid,
    quantity: i32,
}

#[derive(Debug, FromRow)]
struct EventRow {
    status: String,
    per_id_limit: Option<i32>,
}

#[derive(Debug, FromRow)]
struct InventoryRow {
    capacity: i32,
    sold: i32,
}

async fn load_order(pool: &PgPool, order_id: Uuid) -> Result<Option<OrderRow>, CodedError> {
    sqlx::query_as::<_, OrderRow>(
        "SELECT id, event_id, status, total_cents, hold_token, holder_phone, guest_email, version, \
                holder_id_hash, expires_at <= now() AS expired_by_time \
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
        "SELECT id, event_id, status, total_cents, hold_token, holder_phone, guest_email, version, \
                holder_id_hash, expires_at <= now() AS expired_by_time \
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

    let event: Option<EventRow> =
        sqlx::query_as("SELECT status, per_id_limit FROM booking_events WHERE event_id = $1")
            .bind(order.event_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(internal)?;

    let event_cancelled = event
        .as_ref()
        .map(|row| row.status == "cancelled")
        .unwrap_or(false);
    let per_id_limit = event
        .as_ref()
        .and_then(|row| row.per_id_limit)
        .unwrap_or(4)
        .max(1);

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

        let late = status == OrderStatus::Expired
            || (status == OrderStatus::Pending && order.expired_by_time);
        let mut sale_ok = if late {
            late_payment_allowed(state, &mut tx, &order, &items, per_id_limit).await?
        } else {
            true
        };

        if sale_ok {
            sqlx::query("SAVEPOINT sale")
                .execute(&mut *tx)
                .await
                .map_err(internal)?;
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
            } else {
                sqlx::query("ROLLBACK TO SAVEPOINT sale")
                    .execute(&mut *tx)
                    .await
                    .map_err(internal)?;
            }
        }

        if sale_ok {
            OrderStatus::Paid
        } else {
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

async fn late_payment_allowed(
    state: &AppState,
    tx: &mut sqlx::Transaction<'_, sqlx::Postgres>,
    order: &OrderRow,
    items: &[OrderItemRow],
    per_id_limit: i32,
) -> Result<bool, CodedError> {
    let order_quantity: i64 = items.iter().map(|item| i64::from(item.quantity)).sum();
    let existing_quantity: i64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(oi.quantity), 0)::bigint \
         FROM orders o JOIN order_items oi ON oi.order_id = o.id \
         WHERE o.event_id = $1 AND o.holder_id_hash = $2 AND o.id <> $3 \
           AND (o.status = 'paid' OR (o.status = 'pending' AND o.expires_at > now()))",
    )
    .bind(order.event_id)
    .bind(&order.holder_id_hash)
    .bind(order.id)
    .fetch_one(&mut **tx)
    .await
    .map_err(internal)?;
    if existing_quantity + order_quantity > i64::from(per_id_limit) {
        return Ok(false);
    }

    let mut redis = state.redis.clone();
    if let Err(error) = redis_holds::purge_expired(&mut redis, chrono::Utc::now().timestamp()).await
    {
        tracing::warn!(error = %error, "late payment hold check could not purge expired holds");
        return Err(CodedError::internal("holds check failed"));
    }
    let own_items = match redis_holds::get_hold(&mut redis, &order.hold_token)
        .await
        .map_err(|error| {
            tracing::warn!(error = %error, "late payment hold check failed");
            CodedError::internal("holds check failed")
        })? {
        Some(hold) => hold.items,
        None => Vec::new(),
    };

    for item in items {
        let held_total = redis_holds::held_count(&mut redis, item.ticket_type_id)
            .await
            .map_err(|error| {
                tracing::warn!(error = %error, "late payment held count failed");
                CodedError::internal("holds check failed")
            })?;
        let own_held: i32 = own_items
            .iter()
            .filter(|own| own.ticket_type_id == item.ticket_type_id)
            .map(|own| own.quantity)
            .sum();
        let other_held = (held_total - own_held).max(0);
        let inventory: Option<InventoryRow> =
            sqlx::query_as("SELECT capacity, sold FROM inventory WHERE ticket_type_id = $1")
                .bind(item.ticket_type_id)
                .fetch_optional(&mut **tx)
                .await
                .map_err(internal)?;
        match inventory {
            Some(row) if row.sold + item.quantity + other_held <= row.capacity => {}
            _ => return Ok(false),
        }
    }
    Ok(true)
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
