use uuid::Uuid;

use crate::adapters::postgres;
use crate::error::CodedError;
use crate::state::AppState;

pub async fn handle_event_cancelled(
    state: &AppState,
    message_id: Uuid,
    event_id: Uuid,
    reason: &str,
) -> Result<(), CodedError> {
    let mut tx = state.pool.begin().await.map_err(db_error)?;
    if !postgres::insert_inbox(&mut tx, message_id, "ticketing.event_cancelled_consumer")
        .await
        .map_err(db_error)?
    {
        tx.rollback().await.map_err(db_error)?;
        return Ok(());
    }
    sqlx::query(
        "INSERT INTO cancelled_events (event_id, reason) VALUES ($1, $2) \
         ON CONFLICT (event_id) DO NOTHING",
    )
    .bind(event_id)
    .bind(reason)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    sqlx::query(
        "INSERT INTO events (event_id, status, updated_at) VALUES ($1, 'cancelled', now()) \
         ON CONFLICT (event_id) DO UPDATE SET status = 'cancelled', updated_at = now()",
    )
    .bind(event_id)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    sqlx::query(
        "UPDATE tickets SET status = 'void', voided_at = now(), updated_at = now() \
         WHERE event_id = $1 AND status = 'valid'",
    )
    .bind(event_id)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    Ok(())
}

pub async fn handle_refund_completed(
    state: &AppState,
    message_id: Uuid,
    order_id: Uuid,
) -> Result<(), CodedError> {
    let mut tx = state.pool.begin().await.map_err(db_error)?;
    if !postgres::insert_inbox(&mut tx, message_id, "ticketing.refund_completed_consumer")
        .await
        .map_err(db_error)?
    {
        tx.rollback().await.map_err(db_error)?;
        return Ok(());
    }
    sqlx::query(
        "INSERT INTO cancelled_orders (order_id) VALUES ($1) ON CONFLICT (order_id) DO NOTHING",
    )
    .bind(order_id)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    sqlx::query("UPDATE orders SET status = 'cancelled', updated_at = now() WHERE order_id = $1")
        .bind(order_id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    sqlx::query(
        "UPDATE tickets SET status = 'void', voided_at = now(), updated_at = now() \
         WHERE order_id = $1 AND status = 'valid'",
    )
    .bind(order_id)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    sqlx::query(
        "UPDATE tickets SET flagged_for_admin = TRUE, updated_at = now() \
         WHERE order_id = $1 AND status = 'used'",
    )
    .bind(order_id)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    Ok(())
}

fn db_error(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error while voiding tickets");
    CodedError::internal("database error")
}
