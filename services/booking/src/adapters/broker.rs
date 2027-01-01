use anyhow::{Context, Result};
use chrono::{DateTime, Utc};
use futures::StreamExt;
use lapin::options::{
    BasicAckOptions, BasicConsumeOptions, BasicNackOptions, BasicPublishOptions,
    ExchangeDeclareOptions, QueueBindOptions, QueueDeclareOptions,
};
use lapin::types::{AMQPValue, FieldTable};
use lapin::{BasicProperties, Channel, Connection, ConnectionProperties, ExchangeKind};
use metrics::{counter, gauge};
use serde::Deserialize;
use serde_json::Value;
use sqlx::FromRow;
use std::sync::Arc;
use std::time::Duration;
use uuid::Uuid;

use crate::app::cancel_event;
use crate::app::confirm_payment;
use crate::domain::message::EventEnvelope;
use crate::error::CodedError;
use crate::state::AppState;

pub const CONSUMED_ROUTING_KEYS: &[&str] = &[
    "event.published",
    "event.updated",
    "event.cancelled",
    "event.completed",
    "payment.succeeded",
    "invoice.settled",
    "tickets.issued",
    "refund.completed",
];

#[derive(Debug, Clone)]
pub struct Topology {
    pub exchange: String,
    pub queue: String,
    pub dlq_exchange: String,
    pub dlq_queue: String,
    pub dlq_routing_key: String,
}

pub async fn connect(url: &str, topology: &Topology) -> Result<Arc<Connection>> {
    let conn = Connection::connect(url, ConnectionProperties::default())
        .await
        .context("connect to RabbitMQ")?;
    let channel = conn
        .create_channel()
        .await
        .context("open RabbitMQ channel")?;
    declare_topology(&channel, topology).await?;
    Ok(Arc::new(conn))
}

pub async fn declare_topology(channel: &Channel, topology: &Topology) -> Result<()> {
    channel
        .exchange_declare(
            &topology.exchange,
            ExchangeKind::Topic,
            ExchangeDeclareOptions {
                durable: true,
                ..Default::default()
            },
            FieldTable::default(),
        )
        .await
        .context("declare exchange")?;
    channel
        .queue_declare(
            &topology.queue,
            QueueDeclareOptions {
                durable: true,
                ..Default::default()
            },
            FieldTable::default(),
        )
        .await
        .context("declare queue")?;
    for key in CONSUMED_ROUTING_KEYS {
        channel
            .queue_bind(
                &topology.queue,
                &topology.exchange,
                key,
                QueueBindOptions::default(),
                FieldTable::default(),
            )
            .await
            .with_context(|| format!("bind queue to {key}"))?;
    }
    channel
        .exchange_declare(
            &topology.dlq_exchange,
            ExchangeKind::Topic,
            ExchangeDeclareOptions {
                durable: true,
                ..Default::default()
            },
            FieldTable::default(),
        )
        .await
        .context("declare DLQ exchange")?;
    channel
        .queue_declare(
            &topology.dlq_queue,
            QueueDeclareOptions {
                durable: true,
                ..Default::default()
            },
            FieldTable::default(),
        )
        .await
        .context("declare DLQ queue")?;
    channel
        .queue_bind(
            &topology.dlq_queue,
            &topology.dlq_exchange,
            &topology.dlq_routing_key,
            QueueBindOptions::default(),
            FieldTable::default(),
        )
        .await
        .context("bind DLQ queue")?;
    Ok(())
}

pub async fn healthy(conn: &Connection) -> bool {
    conn.status().connected()
}

#[derive(Debug, FromRow)]
struct OutboxRow {
    id: i64,
    routing_key: String,
    payload: Value,
    attempts: i32,
}

#[derive(Debug, FromRow)]
struct BacklogRow {
    routing_key: String,
    count: i64,
}

pub async fn publish_pending_once(state: &AppState) -> Result<usize, CodedError> {
    refresh_outbox_backlog(state).await;
    let rows = sqlx::query_as::<_, OutboxRow>(
        "SELECT id, routing_key, payload, attempts FROM outbox \
         WHERE published_at IS NULL ORDER BY created_at ASC LIMIT 50",
    )
    .fetch_all(&state.pool)
    .await
    .map_err(|error| db_error("read outbox", error))?;

    if rows.is_empty() {
        return Ok(0);
    }

    let channel = state
        .rabbit
        .create_channel()
        .await
        .map_err(|error| broker_error("open publish channel", error))?;
    let exchange = &state.config.rabbitmq_exchange;
    let mut published = 0;

    for row in rows {
        let payload_bytes = serde_json::to_vec(&row.payload)
            .map_err(|error| CodedError::internal(format!("serialize outbox: {error}")))?;
        let properties = BasicProperties::default()
            .with_content_type("application/json".into())
            .with_delivery_mode(2);
        match channel
            .basic_publish(
                exchange,
                &row.routing_key,
                BasicPublishOptions::default(),
                &payload_bytes,
                properties,
            )
            .await
        {
            Ok(confirm) => match confirm.await {
                Ok(_) => {
                    sqlx::query("UPDATE outbox SET published_at = now() WHERE id = $1")
                        .bind(row.id)
                        .execute(&state.pool)
                        .await
                        .map_err(|error| db_error("mark outbox published", error))?;
                    published += 1;
                }
                Err(error) => {
                    record_outbox_failure(state, row.id, row.attempts, &error.to_string()).await;
                }
            },
            Err(error) => {
                record_outbox_failure(state, row.id, row.attempts, &error.to_string()).await;
            }
        }
    }
    Ok(published)
}

async fn record_outbox_failure(state: &AppState, id: i64, attempts: i32, message: &str) {
    let next_attempts = attempts + 1;
    if let Err(error) = sqlx::query("UPDATE outbox SET attempts = attempts + 1 WHERE id = $1")
        .bind(id)
        .execute(&state.pool)
        .await
    {
        tracing::error!(error = %error, "failed to record outbox failure");
    }
    if next_attempts > 10 {
        tracing::error!(outbox_id = id, attempts = next_attempts, error = %message,
            "outbox message exceeded retry limit; manual intervention required");
    } else {
        tracing::warn!(outbox_id = id, attempts = next_attempts, error = %message, "outbox publish failed");
    }
}

async fn refresh_outbox_backlog(state: &AppState) {
    match sqlx::query_as::<_, BacklogRow>(
        "SELECT routing_key, COUNT(*)::bigint AS count FROM outbox \
         WHERE published_at IS NULL GROUP BY routing_key",
    )
    .fetch_all(&state.pool)
    .await
    {
        Ok(rows) => {
            for row in rows {
                gauge!("outbox_backlog", "topic" => row.routing_key).set(row.count as f64);
            }
        }
        Err(error) => {
            tracing::warn!(error = %error, "failed to refresh outbox backlog metric");
        }
    }
}

pub async fn run_consumer(state: AppState) {
    let result = consume_loop(&state).await;
    if let Err(error) = result {
        tracing::error!(error = %error, "booking consumer stopped");
    }
}

async fn consume_loop(state: &AppState) -> Result<()> {
    let channel = state.rabbit.create_channel().await?;
    let mut consumer = channel
        .basic_consume(
            &state.config.rabbitmq_queue,
            &state.config.rabbitmq_consumer_tag,
            BasicConsumeOptions::default(),
            FieldTable::default(),
        )
        .await
        .context("start consumer")?;

    while let Some(delivery) = consumer.next().await {
        let delivery = match delivery {
            Ok(delivery) => delivery,
            Err(error) => {
                tracing::warn!(error = %error, "consumer delivery error");
                continue;
            }
        };
        let parsed: Result<EventEnvelope, _> = serde_json::from_slice(&delivery.data);
        match parsed {
            Ok(envelope) => match handle_envelope(state, &envelope).await {
                Ok(_) => ack_delivery(&delivery).await,
                Err(error) => {
                    let attempts = retry_count(&delivery) + 1;
                    let retry_wait = if attempts >= state.config.rabbitmq_max_attempts {
                        None
                    } else {
                        Some(retry_delay(attempts))
                    };
                    let outcome = if attempts >= state.config.rabbitmq_max_attempts {
                        tracing::warn!(
                            attempts,
                            error = ?error,
                            "message retry limit reached; dead-lettering"
                        );
                        dead_letter(state, &channel, &delivery, attempts, &format!("{error:?}"))
                            .await
                    } else {
                        tracing::warn!(
                            attempts,
                            error = ?error,
                            "message handling failed; scheduling retry"
                        );
                        publish_retry(state, &channel, &delivery, attempts).await
                    };
                    match outcome {
                        Ok(()) => ack_delivery(&delivery).await,
                        Err(publish_error) => {
                            tracing::warn!(
                                error = %publish_error,
                                "failed to route failed message; requeueing"
                            );
                            nack_requeue(&delivery).await;
                        }
                    }
                    if let Some(delay) = retry_wait {
                        tokio::time::sleep(delay).await;
                    }
                }
            },
            Err(error) => {
                tracing::warn!(error = %error, "malformed message; dead-lettering");
                match dead_letter(state, &channel, &delivery, 1, "malformed_envelope").await {
                    Ok(()) => ack_delivery(&delivery).await,
                    Err(publish_error) => {
                        tracing::warn!(
                            error = %publish_error,
                            "failed to dead-letter malformed message; requeueing"
                        );
                        nack_requeue(&delivery).await;
                    }
                }
            }
        }
    }
    Ok(())
}

async fn ack_delivery(delivery: &lapin::message::Delivery) {
    if let Err(error) = delivery.ack(BasicAckOptions::default()).await {
        tracing::warn!(error = %error, "failed to ack message");
    }
}

async fn nack_requeue(delivery: &lapin::message::Delivery) {
    let _ = delivery
        .nack(BasicNackOptions {
            requeue: true,
            ..Default::default()
        })
        .await;
}

fn retry_count(delivery: &lapin::message::Delivery) -> u32 {
    delivery
        .properties
        .headers()
        .as_ref()
        .map(|headers| header_u32(headers, "x-retry-count"))
        .unwrap_or(0)
}

fn header_u32(headers: &FieldTable, key: &str) -> u32 {
    match headers.inner().get(key) {
        Some(AMQPValue::ShortShortUInt(value)) => u32::from(*value),
        Some(AMQPValue::ShortUInt(value)) => u32::from(*value),
        Some(AMQPValue::LongUInt(value)) => *value,
        Some(AMQPValue::ShortShortInt(value)) => u32::from(*value as u8),
        Some(AMQPValue::ShortInt(value)) => u32::from(*value as u16),
        Some(AMQPValue::LongInt(value)) => *value as u32,
        Some(AMQPValue::LongLongInt(value)) => *value as u32,
        _ => 0,
    }
}

fn headers_with(base: Option<&FieldTable>, additions: &[(&str, AMQPValue)]) -> FieldTable {
    let mut headers = base.cloned().unwrap_or_default();
    for (key, value) in additions {
        headers.insert((*key).into(), value.clone());
    }
    headers
}

async fn publish_copy(
    channel: &Channel,
    exchange: &str,
    routing_key: &str,
    delivery: &lapin::message::Delivery,
    headers: FieldTable,
) -> Result<()> {
    let properties = delivery.properties.clone().with_headers(headers);
    let confirmation = channel
        .basic_publish(
            exchange,
            routing_key,
            BasicPublishOptions::default(),
            &delivery.data,
            properties,
        )
        .await
        .context("publish failed message")?;
    confirmation
        .await
        .context("confirm failed message publish")?;
    Ok(())
}

async fn publish_retry(
    state: &AppState,
    channel: &Channel,
    delivery: &lapin::message::Delivery,
    attempts: u32,
) -> Result<()> {
    let headers = headers_with(
        delivery.properties.headers().as_ref(),
        &[("x-retry-count", AMQPValue::LongUInt(attempts))],
    );
    publish_copy(channel, "", &state.config.rabbitmq_queue, delivery, headers).await
}

async fn dead_letter(
    state: &AppState,
    channel: &Channel,
    delivery: &lapin::message::Delivery,
    attempts: u32,
    error: &str,
) -> Result<()> {
    let headers = headers_with(
        delivery.properties.headers().as_ref(),
        &[
            ("x-attempts", AMQPValue::LongUInt(attempts)),
            ("x-error", AMQPValue::LongString(error.to_string().into())),
        ],
    );
    publish_copy(
        channel,
        &state.config.rabbitmq_dlq_exchange,
        &state.config.rabbitmq_dlq_routing_key,
        delivery,
        headers,
    )
    .await
}

fn retry_delay(attempts: u32) -> Duration {
    let exponent = attempts.saturating_sub(1).min(4);
    Duration::from_millis((500u64 << exponent).min(5_000))
}

#[cfg(test)]
mod tests {
    use super::retry_delay;
    use std::time::Duration;

    #[test]
    fn retry_delay_backs_off_and_caps() {
        assert_eq!(retry_delay(1), Duration::from_millis(500));
        assert_eq!(retry_delay(2), Duration::from_millis(1000));
        assert_eq!(retry_delay(3), Duration::from_millis(2000));
        assert_eq!(retry_delay(4), Duration::from_millis(4000));
        assert_eq!(retry_delay(10), Duration::from_millis(5000));
    }
}

pub async fn handle_envelope(state: &AppState, envelope: &EventEnvelope) -> Result<(), CodedError> {
    match envelope.event_type.as_str() {
        "event.published" => handle_event_published(state, envelope).await,
        "event.updated" => handle_event_updated(state, envelope).await,
        "event.cancelled" => cancel_event::handle_event_cancelled(state, envelope).await,
        "event.completed" => handle_event_completed(state, envelope).await,
        "payment.succeeded" => {
            let data: PaymentSucceededData = parse_data(envelope)?;
            let _ = confirm_payment::handle_payment_succeeded(
                state,
                envelope.message_id,
                envelope.request_id,
                data.order_id,
            )
            .await?;
            Ok(())
        }
        "invoice.settled" => {
            let data: InvoiceSettledData = parse_data(envelope)?;
            let _ = confirm_payment::handle_invoice_settled(
                state,
                envelope.message_id,
                envelope.request_id,
                data.order_id,
                data.is_free,
            )
            .await?;
            Ok(())
        }
        "tickets.issued" => {
            let _ = consume_inbox_only(
                state,
                envelope.message_id,
                "booking.tickets_issued_consumer",
            )
            .await?;
            Ok(())
        }
        "refund.completed" => handle_refund_completed(state, envelope).await,
        other => {
            tracing::warn!(event_type = other, "ignoring unknown event type");
            Ok(())
        }
    }
}

#[derive(Debug, Deserialize)]
struct PaymentSucceededData {
    order_id: Uuid,
}

#[derive(Debug, Deserialize)]
struct InvoiceSettledData {
    order_id: Uuid,
    is_free: bool,
}

#[derive(Debug, Deserialize)]
struct RefundCompletedData {
    order_id: Uuid,
}

#[derive(Debug, Deserialize)]
struct TicketTypeData {
    id: Uuid,
    #[serde(default)]
    price_cents: i64,
    #[serde(default = "default_currency")]
    currency_code: String,
    #[serde(default)]
    capacity: i32,
    #[serde(default = "default_on_sale")]
    on_sale: bool,
}

fn default_currency() -> String {
    "KES".to_string()
}

fn default_on_sale() -> bool {
    true
}

#[derive(Debug, Deserialize)]
struct EventPublishedData {
    event_id: Uuid,
    org_id: Option<Uuid>,
    name: String,
    starts_at: DateTime<Utc>,
    ends_at: DateTime<Utc>,
    is_free: bool,
    #[serde(default = "default_per_id_limit")]
    per_id_limit: i32,
    #[serde(default)]
    ticket_types: Vec<TicketTypeData>,
}

#[derive(Debug, Deserialize)]
struct EventUpdatedData {
    event_id: Uuid,
    name: String,
    starts_at: DateTime<Utc>,
    ends_at: DateTime<Utc>,
    #[serde(default = "default_per_id_limit")]
    per_id_limit: i32,
    #[serde(default)]
    ticket_types: Vec<TicketTypeData>,
}

fn default_per_id_limit() -> i32 {
    4
}

#[derive(Debug, Deserialize)]
struct EventCompletedData {
    event_id: Uuid,
}

fn parse_data<T: serde::de::DeserializeOwned>(envelope: &EventEnvelope) -> Result<T, CodedError> {
    serde_json::from_value(envelope.data.clone()).map_err(|error| {
        CodedError::internal(format!("invalid {} data: {error}", envelope.event_type))
    })
}

async fn insert_inbox(
    tx: &mut sqlx::Transaction<'_, sqlx::Postgres>,
    message_id: Uuid,
    consumer: &str,
) -> Result<bool, CodedError> {
    let inserted: Option<Uuid> = sqlx::query_scalar(
        "INSERT INTO inbox (message_id, consumer) VALUES ($1, $2) \
         ON CONFLICT (message_id) DO NOTHING RETURNING message_id",
    )
    .bind(message_id)
    .bind(consumer)
    .fetch_optional(&mut **tx)
    .await
    .map_err(|error| db_error("insert inbox", error))?;
    if inserted.is_none() {
        counter!("inbox_duplicates_total", "consumer" => consumer.to_string()).increment(1);
    }
    Ok(inserted.is_some())
}

async fn consume_inbox_only(
    state: &AppState,
    message_id: Uuid,
    consumer: &str,
) -> Result<bool, CodedError> {
    let mut tx = state
        .pool
        .begin()
        .await
        .map_err(|error| db_error("begin inbox tx", error))?;
    let fresh = insert_inbox(&mut tx, message_id, consumer).await?;
    if fresh {
        tx.commit()
            .await
            .map_err(|error| db_error("commit inbox tx", error))?;
    } else {
        tx.rollback()
            .await
            .map_err(|error| db_error("rollback inbox tx", error))?;
    }
    Ok(fresh)
}

async fn handle_event_published(
    state: &AppState,
    envelope: &EventEnvelope,
) -> Result<(), CodedError> {
    let data: EventPublishedData = parse_data(envelope)?;
    let incoming_version = envelope.aggregate_version.unwrap_or(1);
    let consumer = "booking.event_published_consumer";
    let mut tx = state
        .pool
        .begin()
        .await
        .map_err(|error| db_error("begin event tx", error))?;
    if !insert_inbox(&mut tx, envelope.message_id, consumer).await? {
        tx.rollback()
            .await
            .map_err(|error| db_error("rollback", error))?;
        return Ok(());
    }
    let existing: Option<i64> =
        sqlx::query_scalar("SELECT version FROM booking_events WHERE event_id = $1 FOR UPDATE")
            .bind(data.event_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(|error| db_error("read event version", error))?;
    if existing
        .map(|version| version > incoming_version)
        .unwrap_or(false)
    {
        tx.commit()
            .await
            .map_err(|error| db_error("commit stale", error))?;
        return Ok(());
    }
    sqlx::query(
        "INSERT INTO booking_events \
         (event_id, org_id, name, starts_at, ends_at, is_free, per_id_limit, status, version, updated_at) \
         VALUES ($1, $2, $3, $4, $5, $6, $7, 'published', $8, now()) \
         ON CONFLICT (event_id) DO UPDATE SET \
         org_id = EXCLUDED.org_id, name = EXCLUDED.name, starts_at = EXCLUDED.starts_at, \
         ends_at = EXCLUDED.ends_at, is_free = EXCLUDED.is_free, \
         per_id_limit = EXCLUDED.per_id_limit, \
         status = CASE WHEN booking_events.status IN ('cancelled', 'completed') \
                       THEN booking_events.status ELSE 'published' END, \
         version = EXCLUDED.version, updated_at = now()",
    )
    .bind(data.event_id)
    .bind(data.org_id)
    .bind(&data.name)
    .bind(data.starts_at)
    .bind(data.ends_at)
    .bind(data.is_free)
    .bind(data.per_id_limit)
    .bind(incoming_version)
    .execute(&mut *tx)
    .await
    .map_err(|error| db_error("upsert event", error))?;
    sync_inventory(&mut tx, data.event_id, &data.ticket_types).await?;
    tx.commit()
        .await
        .map_err(|error| db_error("commit event", error))?;
    Ok(())
}

async fn handle_event_updated(
    state: &AppState,
    envelope: &EventEnvelope,
) -> Result<(), CodedError> {
    let data: EventUpdatedData = parse_data(envelope)?;
    let incoming_version = envelope.aggregate_version.unwrap_or(1);
    let consumer = "booking.event_updated_consumer";
    let mut tx = state
        .pool
        .begin()
        .await
        .map_err(|error| db_error("begin event tx", error))?;
    if !insert_inbox(&mut tx, envelope.message_id, consumer).await? {
        tx.rollback()
            .await
            .map_err(|error| db_error("rollback", error))?;
        return Ok(());
    }
    let existing: Option<i64> =
        sqlx::query_scalar("SELECT version FROM booking_events WHERE event_id = $1 FOR UPDATE")
            .bind(data.event_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(|error| db_error("read event version", error))?;
    if existing
        .map(|version| version > incoming_version)
        .unwrap_or(false)
    {
        tx.commit()
            .await
            .map_err(|error| db_error("commit stale", error))?;
        return Ok(());
    }
    sqlx::query(
        "INSERT INTO booking_events \
         (event_id, name, starts_at, ends_at, per_id_limit, status, version, updated_at) \
         VALUES ($1, $2, $3, $4, $5, 'published', $6, now()) \
         ON CONFLICT (event_id) DO UPDATE SET \
         name = EXCLUDED.name, starts_at = EXCLUDED.starts_at, ends_at = EXCLUDED.ends_at, \
         per_id_limit = EXCLUDED.per_id_limit, \
         version = EXCLUDED.version, updated_at = now()",
    )
    .bind(data.event_id)
    .bind(&data.name)
    .bind(data.starts_at)
    .bind(data.ends_at)
    .bind(data.per_id_limit)
    .bind(incoming_version)
    .execute(&mut *tx)
    .await
    .map_err(|error| db_error("update event", error))?;
    sync_inventory(&mut tx, data.event_id, &data.ticket_types).await?;
    tx.commit()
        .await
        .map_err(|error| db_error("commit event", error))?;
    Ok(())
}

async fn sync_inventory(
    tx: &mut sqlx::Transaction<'_, sqlx::Postgres>,
    event_id: Uuid,
    ticket_types: &[TicketTypeData],
) -> Result<(), CodedError> {
    for ticket_type in ticket_types {
        sqlx::query(
            "INSERT INTO inventory \
             (ticket_type_id, event_id, capacity, sold, price_cents, currency_code, \
              on_sale, version, updated_at) \
             VALUES ($1, $2, $3, 0, $4, $5, $6, 1, now()) \
             ON CONFLICT (ticket_type_id) DO UPDATE SET \
             event_id = EXCLUDED.event_id, \
             capacity = GREATEST(inventory.sold, EXCLUDED.capacity), \
             price_cents = EXCLUDED.price_cents, \
             currency_code = EXCLUDED.currency_code, \
             on_sale = EXCLUDED.on_sale, \
             version = inventory.version + 1, \
             updated_at = now()",
        )
        .bind(ticket_type.id)
        .bind(event_id)
        .bind(ticket_type.capacity)
        .bind(ticket_type.price_cents)
        .bind(&ticket_type.currency_code)
        .bind(ticket_type.on_sale)
        .execute(&mut **tx)
        .await
        .map_err(|error| db_error("sync inventory", error))?;
    }
    let incoming_ids: Vec<Uuid> = ticket_types.iter().map(|item| item.id).collect();
    sqlx::query(
        "UPDATE inventory SET on_sale = FALSE, version = version + 1, updated_at = now() \
         WHERE event_id = $1 AND on_sale = TRUE AND NOT (ticket_type_id = ANY($2::uuid[]))",
    )
    .bind(event_id)
    .bind(incoming_ids)
    .execute(&mut **tx)
    .await
    .map_err(|error| db_error("disable removed ticket types", error))?;
    Ok(())
}

async fn handle_event_completed(
    state: &AppState,
    envelope: &EventEnvelope,
) -> Result<(), CodedError> {
    let data: EventCompletedData = parse_data(envelope)?;
    let incoming_version = envelope.aggregate_version.unwrap_or(1);
    let consumer = "booking.event_completed_consumer";
    let mut tx = state
        .pool
        .begin()
        .await
        .map_err(|error| db_error("begin event tx", error))?;
    if !insert_inbox(&mut tx, envelope.message_id, consumer).await? {
        tx.rollback()
            .await
            .map_err(|error| db_error("rollback", error))?;
        return Ok(());
    }
    let existing: Option<i64> =
        sqlx::query_scalar("SELECT version FROM booking_events WHERE event_id = $1 FOR UPDATE")
            .bind(data.event_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(|error| db_error("read event version", error))?;
    if existing
        .map(|version| version > incoming_version)
        .unwrap_or(false)
    {
        tx.commit()
            .await
            .map_err(|error| db_error("commit stale", error))?;
        return Ok(());
    }
    sqlx::query(
        "INSERT INTO booking_events (event_id, status, version, updated_at) \
         VALUES ($1, 'completed', $2, now()) \
         ON CONFLICT (event_id) DO UPDATE SET \
         status = 'completed', version = EXCLUDED.version, updated_at = now()",
    )
    .bind(data.event_id)
    .bind(incoming_version)
    .execute(&mut *tx)
    .await
    .map_err(|error| db_error("complete event", error))?;
    tx.commit()
        .await
        .map_err(|error| db_error("commit event", error))?;
    Ok(())
}

async fn handle_refund_completed(
    state: &AppState,
    envelope: &EventEnvelope,
) -> Result<(), CodedError> {
    let data: RefundCompletedData = parse_data(envelope)?;
    let consumer = "booking.refund_completed_consumer";
    let mut tx = state
        .pool
        .begin()
        .await
        .map_err(|error| db_error("begin refund tx", error))?;
    if !insert_inbox(&mut tx, envelope.message_id, consumer).await? {
        tx.rollback()
            .await
            .map_err(|error| db_error("rollback", error))?;
        return Ok(());
    }
    sqlx::query(
        "UPDATE orders SET status = 'refunded', version = version + 1, updated_at = now() \
         WHERE id = $1 AND status IN ('paid', 'rejected')",
    )
    .bind(data.order_id)
    .execute(&mut *tx)
    .await
    .map_err(|error| db_error("mark order refunded", error))?;
    tx.commit()
        .await
        .map_err(|error| db_error("commit refund", error))?;
    Ok(())
}

fn db_error(context: &str, error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, context, "database error");
    CodedError::internal("database error")
}

fn broker_error(context: &str, error: lapin::Error) -> CodedError {
    tracing::error!(error = %error, context, "broker error");
    CodedError::internal("broker error")
}
