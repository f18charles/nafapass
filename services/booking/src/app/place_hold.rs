use chrono::{Duration, Utc};
use metrics::counter;
use sqlx::FromRow;
use uuid::Uuid;

use crate::adapters::redis_holds::{self, PlaceHoldOutcome};
use crate::domain::hold::{
    validate_hold_items, HoldItemRequest, HoldValidationError, StoredHold, StoredHoldItem,
};
use crate::domain::holder_id::HolderIdCrypto;
use crate::domain::inventory::available;
use crate::error::{AppError, CodedError};
use crate::state::AppState;
use crate::transport::auth::AuthContext;

#[derive(Debug, Clone)]
pub struct PlaceHoldInput {
    pub event_id: Uuid,
    pub items: Vec<HoldItemRequest>,
}

#[derive(Debug, Clone)]
pub struct PlaceHoldResult {
    pub hold_token: String,
    pub expires_at: i64,
    pub items: Vec<PlaceHoldResultItem>,
}

#[derive(Debug, Clone)]
pub struct PlaceHoldResultItem {
    pub ticket_type_id: Uuid,
    pub quantity: i32,
    pub unit_price_cents: i64,
}

#[derive(Debug, FromRow)]
struct InventoryRow {
    ticket_type_id: Uuid,
    event_id: Uuid,
    capacity: i32,
    sold: i32,
    price_cents: i64,
    currency_code: String,
    on_sale: bool,
}

#[derive(Debug, FromRow)]
struct EventStatusRow {
    status: String,
}

pub async fn place_hold(
    state: &AppState,
    auth: &AuthContext,
    input: PlaceHoldInput,
) -> Result<PlaceHoldResult, CodedError> {
    validate_hold_items(&input.items, state.config.max_tickets_per_hold).map_err(map_validation)?;

    if let Some(status) =
        sqlx::query_as::<_, EventStatusRow>("SELECT status FROM booking_events WHERE event_id = $1")
            .bind(input.event_id)
            .fetch_optional(&state.pool)
            .await
            .map_err(internal)?
    {
        if status.status == "cancelled" || status.status == "completed" {
            return Err(
                AppError::with_code("booking.event_unavailable").conflict("event is not on sale")
            );
        }
    }

    let ids: Vec<Uuid> = input.items.iter().map(|item| item.ticket_type_id).collect();
    let rows = sqlx::query_as::<_, InventoryRow>(
        "SELECT ticket_type_id, event_id, capacity, sold, price_cents, currency_code, on_sale \
         FROM inventory WHERE ticket_type_id = ANY($1)",
    )
    .bind(&ids)
    .fetch_all(&state.pool)
    .await
    .map_err(internal)?;

    if rows.len() != ids.len() {
        return Err(
            AppError::with_code("booking.ticket_type_invalid").validation("ticket type not found")
        );
    }

    let mut stored_items = Vec::with_capacity(input.items.len());
    for item in &input.items {
        let row = rows
            .iter()
            .find(|row| row.ticket_type_id == item.ticket_type_id)
            .expect("row count checked");
        if row.event_id != input.event_id {
            return Err(AppError::with_code("booking.ticket_type_mismatch")
                .validation("ticket type does not belong to event"));
        }
        if !row.on_sale {
            return Err(AppError::with_code("booking.ticket_type_unavailable")
                .conflict("ticket type is not on sale"));
        }
        stored_items.push(StoredHoldItem {
            ticket_type_id: item.ticket_type_id,
            quantity: item.quantity,
            available: available(row.capacity, row.sold),
            unit_price_cents: row.price_cents,
            currency_code: row.currency_code.clone(),
        });
    }

    let token = Uuid::new_v4().to_string();
    let now = Utc::now();
    let expires_at = now + Duration::seconds(state.config.hold_ttl_seconds);
    let mut redis = state.redis.clone();

    let id_hash = HolderIdCrypto::new(state.config.holder_id_key).hash_hex(auth.id_number());
    let stored_hold = StoredHold {
        event_id: input.event_id,
        phone: auth.phone().to_string(),
        id_hash,
        expires_at: expires_at.timestamp(),
        items: stored_items.clone(),
    };
    let outcome = redis_holds::place_hold(&mut redis, &token, now.timestamp(), &stored_hold)
        .await
        .map_err(|error| {
            tracing::warn!(error = %error, "Redis hold operation failed");
            AppError::with_code("booking.holds_unavailable")
                .unavailable("seat holds are temporarily unavailable")
        })?;

    match outcome {
        PlaceHoldOutcome::Placed => {
            counter!("domain_hold_total", "entity" => "hold", "action" => "placed").increment(1);
            Ok(PlaceHoldResult {
                hold_token: token,
                expires_at: expires_at.timestamp(),
                items: stored_items
                    .into_iter()
                    .map(|item| PlaceHoldResultItem {
                        ticket_type_id: item.ticket_type_id,
                        quantity: item.quantity,
                        unit_price_cents: item.unit_price_cents,
                    })
                    .collect(),
            })
        }
        PlaceHoldOutcome::SoldOut(_) => {
            Err(AppError::with_code("booking.seat_unavailable")
                .conflict("not enough seats available"))
        }
        PlaceHoldOutcome::LimitPhone | PlaceHoldOutcome::LimitId => {
            Err(AppError::with_code("booking.hold_limit_reached")
                .conflict("one active hold per person and event is allowed"))
        }
    }
}

fn map_validation(error: HoldValidationError) -> CodedError {
    match error {
        HoldValidationError::EmptyItems
        | HoldValidationError::InvalidQuantity
        | HoldValidationError::DuplicateTicketType
        | HoldValidationError::OverLimit => {
            AppError::with_code("booking.invalid_quantity").validation(error.to_string())
        }
    }
}

fn internal(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error while placing hold");
    CodedError::internal("database error")
}
