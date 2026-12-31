use anyhow::{Context, Result};
use lapin::options::{ExchangeDeclareOptions, QueueBindOptions, QueueDeclareOptions};
use lapin::types::FieldTable;
use lapin::{Channel, Connection, ConnectionProperties, ExchangeKind};
use std::sync::Arc;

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
