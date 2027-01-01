use anyhow::{Context, Result};
use futures::StreamExt;
use lapin::options::{
    BasicAckOptions, BasicConsumeOptions, BasicNackOptions, BasicPublishOptions,
    ExchangeDeclareOptions, QueueBindOptions, QueueDeclareOptions,
};
use lapin::types::{AMQPValue, FieldTable};
use lapin::{BasicProperties, Channel, Connection, ConnectionProperties, ExchangeKind};
use metrics::gauge;
use serde::Deserialize;
use serde_json::Value;
use sqlx::FromRow;
use std::sync::Arc;
use std::time::Duration;
use uuid::Uuid;

use crate::app::{issue_tickets, sync_events, void_tickets};
use crate::domain::message::EventEnvelope;
use crate::error::CodedError;
use crate::state::AppState;

pub const CONSUMED_ROUTING_KEYS: &[&str] = &[
    "order.paid",
    "event.published",
    "event.updated",
    "event.cancelled",
    "event.completed",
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
        tracing::error!(error = %error, "ticketing consumer stopped");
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
        "order.paid" => {
            let data: issue_tickets::OrderPaidData = parse_data(envelope)?;
            let outcome = issue_tickets::handle_order_paid(
                state,
                envelope.message_id,
                envelope.request_id,
                data,
            )
            .await?;
            tracing::info!(outcome = ?outcome, "order.paid handled");
            Ok(())
        }
        "event.published" => sync_events::handle_event_published(state, envelope).await,
        "event.updated" => sync_events::handle_event_updated(state, envelope).await,
        "event.completed" => sync_events::handle_event_completed(state, envelope).await,
        "event.cancelled" => {
            let data: EventCancelledData = parse_data(envelope)?;
            void_tickets::handle_event_cancelled(
                state,
                envelope.message_id,
                data.event_id,
                &data.reason,
            )
            .await
        }
        "refund.completed" => {
            let data: RefundCompletedData = parse_data(envelope)?;
            void_tickets::handle_refund_completed(state, envelope.message_id, data.order_id).await
        }
        other => {
            tracing::warn!(event_type = other, "ignoring unknown event type");
            Ok(())
        }
    }
}

#[derive(Debug, Deserialize)]
struct EventCancelledData {
    event_id: Uuid,
    #[serde(default)]
    reason: String,
}

#[derive(Debug, Deserialize)]
struct RefundCompletedData {
    order_id: Uuid,
}

fn parse_data<T: serde::de::DeserializeOwned>(envelope: &EventEnvelope) -> Result<T, CodedError> {
    serde_json::from_value(envelope.data.clone()).map_err(|error| {
        CodedError::internal(format!("invalid {} data: {error}", envelope.event_type))
    })
}

fn db_error(context: &str, error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, context, "database error");
    CodedError::internal("database error")
}

fn broker_error(context: &str, error: lapin::Error) -> CodedError {
    tracing::error!(error = %error, context, "broker error");
    CodedError::internal("broker error")
}
