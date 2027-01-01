use chrono::Utc;
use serde::{Deserialize, Serialize};
use sqlx::FromRow;
use uuid::Uuid;

use crate::adapters::redis_holds;
use crate::error::{AppError, CodedError};
use crate::state::AppState;

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct CapacityCheckRequest {
    pub event_id: String,
    pub ticket_type_id: String,
    pub proposed_capacity: i32,
    #[serde(default)]
    pub request_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CapacityCheckResponse {
    pub allowed: bool,
    pub current_sold: i32,
    pub current_held: i32,
    pub message: String,
}

#[derive(Debug, FromRow)]
struct InventoryRow {
    event_id: Uuid,
    sold: i32,
}

pub async fn check_capacity(
    state: &AppState,
    request: CapacityCheckRequest,
) -> Result<CapacityCheckResponse, CodedError> {
    let event_id = Uuid::parse_str(&request.event_id).map_err(|_| {
        AppError::with_code("booking.invalid_request").validation("invalid event_id")
    })?;
    let ticket_type_id = Uuid::parse_str(&request.ticket_type_id).map_err(|_| {
        AppError::with_code("booking.invalid_request").validation("invalid ticket_type_id")
    })?;
    if request.proposed_capacity < 0 {
        return Ok(CapacityCheckResponse {
            allowed: false,
            current_sold: 0,
            current_held: 0,
            message: "proposed capacity must not be negative".to_string(),
        });
    }

    let mut redis = state.redis.clone();
    if let Err(error) = redis_holds::purge_expired(&mut redis, Utc::now().timestamp()).await {
        tracing::warn!(error = %error, "capacity check could not purge expired holds");
    }
    let held = redis_holds::held_count(&mut redis, ticket_type_id)
        .await
        .map_err(|error| {
            tracing::warn!(error = %error, "capacity check could not read held count");
            AppError::with_code("booking.holds_unavailable")
                .unavailable("seat holds are temporarily unavailable")
        })?;

    let row = sqlx::query_as::<_, InventoryRow>(
        "SELECT event_id, sold FROM inventory WHERE ticket_type_id = $1",
    )
    .bind(ticket_type_id)
    .fetch_optional(&state.pool)
    .await
    .map_err(|error| {
        tracing::error!(error = %error, "capacity check database error");
        CodedError::internal("database error")
    })?;

    let Some(row) = row else {
        return Ok(CapacityCheckResponse {
            allowed: false,
            current_sold: 0,
            current_held: held,
            message: "ticket type not found".to_string(),
        });
    };
    if row.event_id != event_id {
        return Ok(CapacityCheckResponse {
            allowed: false,
            current_sold: row.sold,
            current_held: held,
            message: "ticket type does not belong to event".to_string(),
        });
    }
    if request.proposed_capacity < row.sold.saturating_add(held) {
        return Ok(CapacityCheckResponse {
            allowed: false,
            current_sold: row.sold,
            current_held: held,
            message: "proposed capacity is below sold plus held".to_string(),
        });
    }

    postgres_update_capacity(state, ticket_type_id, request.proposed_capacity).await?;
    Ok(CapacityCheckResponse {
        allowed: true,
        current_sold: row.sold,
        current_held: held,
        message: "capacity updated".to_string(),
    })
}

async fn postgres_update_capacity(
    state: &AppState,
    ticket_type_id: Uuid,
    capacity: i32,
) -> Result<(), CodedError> {
    sqlx::query(
        "UPDATE inventory SET capacity = $1, version = version + 1, updated_at = now() \
         WHERE ticket_type_id = $2 AND capacity <> $1",
    )
    .bind(capacity)
    .bind(ticket_type_id)
    .execute(&state.pool)
    .await
    .map_err(|error| {
        tracing::error!(error = %error, "capacity update failed");
        CodedError::internal("database error")
    })?;
    Ok(())
}
