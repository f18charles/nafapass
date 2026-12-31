use metrics::counter;
use sqlx::FromRow;
use uuid::Uuid;

use crate::adapters::redis_holds;
use crate::error::CodedError;
use crate::state::AppState;

#[derive(Debug, FromRow)]
struct DueOrder {
    id: Uuid,
    hold_token: String,
}

pub async fn expire_due_orders(state: &AppState) -> Result<usize, CodedError> {
    let due = sqlx::query_as::<_, DueOrder>(
        "SELECT id, hold_token FROM orders \
         WHERE status = 'pending' AND expires_at <= now() \
         ORDER BY expires_at LIMIT 100",
    )
    .fetch_all(&state.pool)
    .await
    .map_err(internal)?;

    let mut expired = 0;
    let mut redis = state.redis.clone();
    for order in due {
        let updated: Option<Uuid> = sqlx::query_scalar(
            "UPDATE orders SET status = 'expired', version = version + 1, updated_at = now() \
             WHERE id = $1 AND status = 'pending' RETURNING id",
        )
        .bind(order.id)
        .fetch_optional(&state.pool)
        .await
        .map_err(internal)?;
        if updated.is_some() {
            expired += 1;
            counter!("domain_order_total", "entity" => "order", "action" => "expired").increment(1);
            if let Err(error) = redis_holds::release_hold(&mut redis, &order.hold_token).await {
                tracing::warn!(error = %error, "failed to release expired order hold");
            }
        }
    }
    Ok(expired)
}

fn internal(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error while expiring orders");
    CodedError::internal("database error")
}
