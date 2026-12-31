use anyhow::{Context, Result};
use serde_json::Value;
use sqlx::migrate::Migrator;
use sqlx::postgres::{PgConnection, PgPool, PgPoolOptions};
use sqlx::types::Json;
use sqlx::Transaction;
use std::time::Duration;
use uuid::Uuid;

pub static MIGRATOR: Migrator = sqlx::migrate!("./migrations");

pub async fn connect(database_url: &str, max_connections: u32) -> Result<PgPool> {
    let pool = PgPoolOptions::new()
        .max_connections(max_connections)
        .acquire_timeout(Duration::from_secs(10))
        .after_connect(|conn, _meta| {
            Box::pin(async move {
                sqlx::query("SET search_path TO ticketing")
                    .execute(&mut *conn)
                    .await?;
                Ok(())
            })
        })
        .connect(database_url)
        .await
        .context("connect to PostgreSQL")?;
    Ok(pool)
}

pub async fn migrate(pool: &PgPool) -> Result<()> {
    MIGRATOR
        .run(pool)
        .await
        .context("run ticketing migrations")?;
    Ok(())
}

pub async fn ping(pool: &PgPool) -> Result<()> {
    sqlx::query_scalar::<_, i32>("SELECT 1")
        .fetch_one(pool)
        .await
        .context("ping PostgreSQL")?;
    Ok(())
}

pub async fn insert_outbox(
    conn: &mut PgConnection,
    routing_key: &str,
    payload: &Value,
    headers: &Value,
) -> Result<(), sqlx::Error> {
    sqlx::query("INSERT INTO outbox (routing_key, payload, headers) VALUES ($1, $2, $3)")
        .bind(routing_key)
        .bind(Json(payload.clone()))
        .bind(Json(headers.clone()))
        .execute(conn)
        .await?;
    Ok(())
}

pub async fn insert_inbox(
    tx: &mut Transaction<'_, sqlx::Postgres>,
    message_id: Uuid,
    consumer: &str,
) -> Result<bool, sqlx::Error> {
    let inserted: Option<Uuid> = sqlx::query_scalar(
        "INSERT INTO inbox (message_id, consumer) VALUES ($1, $2) \
         ON CONFLICT (message_id) DO NOTHING RETURNING message_id",
    )
    .bind(message_id)
    .bind(consumer)
    .fetch_optional(&mut **tx)
    .await?;
    Ok(inserted.is_some())
}
