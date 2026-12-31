use chrono::{DateTime, Utc};
use serde::Deserialize;
use uuid::Uuid;

use crate::adapters::postgres;
use crate::domain::message::EventEnvelope;
use crate::error::CodedError;
use crate::state::AppState;

#[derive(Debug, Deserialize)]
struct EventData {
    event_id: Uuid,
    name: String,
    #[serde(default)]
    venue_name: String,
    starts_at: DateTime<Utc>,
    ends_at: DateTime<Utc>,
    #[serde(default)]
    staff_user_ids: Vec<Uuid>,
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

pub async fn handle_event_published(
    state: &AppState,
    envelope: &EventEnvelope,
) -> Result<(), CodedError> {
    sync_event(state, envelope, "ticketing.event_published_consumer").await
}

pub async fn handle_event_updated(
    state: &AppState,
    envelope: &EventEnvelope,
) -> Result<(), CodedError> {
    sync_event(state, envelope, "ticketing.event_updated_consumer").await
}

async fn sync_event(
    state: &AppState,
    envelope: &EventEnvelope,
    consumer: &str,
) -> Result<(), CodedError> {
    let data: EventData = parse_data(envelope)?;
    let incoming_version = envelope.aggregate_version.unwrap_or(1);
    let mut tx = state.pool.begin().await.map_err(db_error)?;
    if !postgres::insert_inbox(&mut tx, envelope.message_id, consumer)
        .await
        .map_err(db_error)?
    {
        tx.rollback().await.map_err(db_error)?;
        return Ok(());
    }
    let existing: Option<i64> =
        sqlx::query_scalar("SELECT version FROM events WHERE event_id = $1 FOR UPDATE")
            .bind(data.event_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(db_error)?;
    if existing
        .map(|version| version > incoming_version)
        .unwrap_or(false)
    {
        tx.commit().await.map_err(db_error)?;
        return Ok(());
    }
    sqlx::query(
        "INSERT INTO events \
         (event_id, name, venue_name, starts_at, ends_at, status, version, updated_at) \
         VALUES ($1, $2, $3, $4, $5, 'published', $6, now()) \
         ON CONFLICT (event_id) DO UPDATE SET \
         name = EXCLUDED.name, venue_name = EXCLUDED.venue_name, \
         starts_at = EXCLUDED.starts_at, ends_at = EXCLUDED.ends_at, \
         status = CASE WHEN events.status IN ('cancelled', 'completed') \
                       THEN events.status ELSE 'published' END, \
         version = EXCLUDED.version, updated_at = now()",
    )
    .bind(data.event_id)
    .bind(&data.name)
    .bind(&data.venue_name)
    .bind(data.starts_at)
    .bind(data.ends_at)
    .bind(incoming_version)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    sqlx::query("DELETE FROM event_staff WHERE event_id = $1")
        .bind(data.event_id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    for user_id in &data.staff_user_ids {
        sqlx::query(
            "INSERT INTO event_staff (event_id, user_id) VALUES ($1, $2) \
             ON CONFLICT (event_id, user_id) DO NOTHING",
        )
        .bind(data.event_id)
        .bind(user_id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    Ok(())
}

pub async fn handle_event_completed(
    state: &AppState,
    envelope: &EventEnvelope,
) -> Result<(), CodedError> {
    let data: EventCompletedData = parse_data(envelope)?;
    let incoming_version = envelope.aggregate_version.unwrap_or(1);
    let mut tx = state.pool.begin().await.map_err(db_error)?;
    if !postgres::insert_inbox(
        &mut tx,
        envelope.message_id,
        "ticketing.event_completed_consumer",
    )
    .await
    .map_err(db_error)?
    {
        tx.rollback().await.map_err(db_error)?;
        return Ok(());
    }
    let existing: Option<i64> =
        sqlx::query_scalar("SELECT version FROM events WHERE event_id = $1 FOR UPDATE")
            .bind(data.event_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(db_error)?;
    if existing
        .map(|version| version > incoming_version)
        .unwrap_or(false)
    {
        tx.commit().await.map_err(db_error)?;
        return Ok(());
    }
    sqlx::query(
        "INSERT INTO events (event_id, status, version, updated_at) \
         VALUES ($1, 'completed', $2, now()) \
         ON CONFLICT (event_id) DO UPDATE SET \
         status = 'completed', version = EXCLUDED.version, updated_at = now()",
    )
    .bind(data.event_id)
    .bind(incoming_version)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    Ok(())
}

fn db_error(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error while syncing events read model");
    CodedError::internal("database error")
}
