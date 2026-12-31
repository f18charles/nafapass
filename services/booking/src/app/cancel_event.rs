use metrics::counter;
use serde_json::Value;
use uuid::Uuid;

use crate::adapters::redis_holds;
use crate::domain::message::EventEnvelope;
use crate::error::CodedError;
use crate::state::AppState;

pub async fn handle_event_cancelled(
    state: &AppState,
    envelope: &EventEnvelope,
) -> Result<(), CodedError> {
    let event_id = envelope
        .data
        .get("event_id")
        .and_then(Value::as_str)
        .and_then(|value| Uuid::parse_str(value).ok())
        .ok_or_else(|| CodedError::internal("event.cancelled data missing event_id"))?;
    let aggregate_version = envelope.aggregate_version.unwrap_or(1);
    let consumer = "booking.event_cancelled_consumer";

    let mut tx = state.pool.begin().await.map_err(internal)?;
    let inserted: Option<Uuid> = sqlx::query_scalar(
        "INSERT INTO inbox (message_id, consumer) VALUES ($1, $2) \
         ON CONFLICT (message_id) DO NOTHING RETURNING message_id",
    )
    .bind(envelope.message_id)
    .bind(consumer)
    .fetch_optional(&mut *tx)
    .await
    .map_err(internal)?;
    if inserted.is_none() {
        tx.rollback().await.map_err(internal)?;
        counter!("inbox_duplicates_total", "consumer" => consumer).increment(1);
        return Ok(());
    }

    let existing: Option<i64> =
        sqlx::query_scalar("SELECT version FROM booking_events WHERE event_id = $1 FOR UPDATE")
            .bind(event_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(internal)?;
    if existing
        .map(|version| version > aggregate_version)
        .unwrap_or(false)
    {
        tx.commit().await.map_err(internal)?;
        return Ok(());
    }

    sqlx::query(
        "INSERT INTO booking_events (event_id, status, version, updated_at) \
         VALUES ($1, 'cancelled', $2, now()) \
         ON CONFLICT (event_id) DO UPDATE \
         SET status = 'cancelled', version = EXCLUDED.version, updated_at = now()",
    )
    .bind(event_id)
    .bind(aggregate_version)
    .execute(&mut *tx)
    .await
    .map_err(internal)?;
    tx.commit().await.map_err(internal)?;

    let mut redis = state.redis.clone();
    match redis_holds::release_event_holds(&mut redis, event_id).await {
        Ok(released) => {
            tracing::info!(event_id = %event_id, released, "event cancelled; holds released");
        }
        Err(error) => {
            tracing::warn!(error = %error, event_id = %event_id, "failed to release holds on cancellation");
        }
    }
    counter!("domain_event_total", "entity" => "event", "action" => "cancelled").increment(1);
    Ok(())
}

fn internal(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error while cancelling event");
    CodedError::internal("database error")
}
