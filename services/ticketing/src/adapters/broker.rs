use anyhow::{Context, Result};
use futures::StreamExt;
use lapin::options::{
    BasicAckOptions, BasicConsumeOptions, BasicNackOptions, BasicPublishOptions,
    ExchangeDeclareOptions, QueueBindOptions, QueueDeclareOptions,
};
use lapin::types::FieldTable;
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

pub async fn connect(url: &str, exchange: &str, queue: &str) -> Result<Arc<Connection>> {
    let conn = Connection::connect(url, ConnectionProperties::default())
        .await
        .context("connect to RabbitMQ")?;
    let channel = conn
        .create_channel()
        .await
        .context("open RabbitMQ channel")?;
    declare_topology(&channel, exchange, queue).await?;
    Ok(Arc::new(conn))
}

pub async fn declare_topology(channel: &Channel, exchange: &str, queue: &str) -> Result<()> {
    channel
        .exchange_declare(
            exchange,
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
            queue,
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
                queue,
                exchange,
                key,
                QueueBindOptions::default(),
                FieldTable::default(),
            )
            .await
            .with_context(|| format!("bind queue to {key}"))?;
    }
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
                Ok(_) => {
                    if let Err(error) = delivery.ack(BasicAckOptions::default()).await {
                        tracing::warn!(error = %error, "failed to ack message");
                    }
                }
                Err(error) => {
                    tracing::warn!(error = ?error, "message handling failed; requeueing");
                    let _ = delivery
                        .nack(BasicNackOptions {
                            requeue: true,
                            ..Default::default()
                        })
                        .await;
                    tokio::time::sleep(Duration::from_millis(500)).await;
                }
            },
            Err(error) => {
                tracing::warn!(error = %error, "discarding malformed message");
                let _ = delivery
                    .nack(BasicNackOptions {
                        requeue: false,
                        ..Default::default()
                    })
                    .await;
            }
        }
    }
    Ok(())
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
