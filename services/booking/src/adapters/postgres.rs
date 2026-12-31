use anyhow::{Context, Result};
use serde_json::Value;
use sqlx::migrate::Migrator;
use sqlx::postgres::{PgPool, PgPoolOptions};
use sqlx::types::Json;
use std::time::Duration;

pub static MIGRATOR: Migrator = sqlx::migrate!("./migrations");

pub async fn connect(database_url: &str, max_connections: u32) -> Result<PgPool> {
    let pool = PgPoolOptions::new()
        .max_connections(max_connections)
        .acquire_timeout(Duration::from_secs(10))
        .after_connect(|conn, _meta| {
            Box::pin(async move {
                sqlx::query("SET search_path TO booking")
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
    MIGRATOR.run(pool).await.context("run booking migrations")?;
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
    conn: &mut sqlx::PgConnection,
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
