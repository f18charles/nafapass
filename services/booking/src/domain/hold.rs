use serde::{Deserialize, Serialize};
use thiserror::Error;
use uuid::Uuid;

#[derive(Debug, Clone, Deserialize, Serialize, PartialEq, Eq)]
pub struct HoldItemRequest {
    pub ticket_type_id: Uuid,
    pub quantity: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct StoredHoldItem {
    pub ticket_type_id: Uuid,
    pub quantity: i32,
    pub available: i32,
    pub unit_price_cents: i64,
    pub currency_code: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct StoredHold {
    pub event_id: Uuid,
    pub phone: String,
    pub id_number: String,
    pub expires_at: i64,
    pub items: Vec<StoredHoldItem>,
}

#[derive(Debug, Error, PartialEq, Eq)]
pub enum HoldValidationError {
    #[error("hold must contain at least one item")]
    EmptyItems,
    #[error("quantity must be positive")]
    InvalidQuantity,
    #[error("duplicate ticket type in hold")]
    DuplicateTicketType,
    #[error("total quantity exceeds per-hold limit")]
    OverLimit,
}

pub fn validate_hold_items(
    items: &[HoldItemRequest],
    max_tickets: i32,
) -> Result<(), HoldValidationError> {
    if items.is_empty() {
        return Err(HoldValidationError::EmptyItems);
    }

    let mut total: i64 = 0;
    let mut seen = std::collections::HashSet::new();
    for item in items {
        if item.quantity <= 0 {
            return Err(HoldValidationError::InvalidQuantity);
        }
        if !seen.insert(item.ticket_type_id) {
            return Err(HoldValidationError::DuplicateTicketType);
        }
        total += i64::from(item.quantity);
    }

    if total > i64::from(max_tickets) {
        return Err(HoldValidationError::OverLimit);
    }
    Ok(())
}

pub fn summarize_items(items: &[StoredHoldItem]) -> (i64, String) {
    let total = items
        .iter()
        .map(|item| i64::from(item.quantity) * item.unit_price_cents)
        .sum();
    let currency = items
        .first()
        .map(|item| item.currency_code.clone())
        .unwrap_or_else(|| "KES".to_string());
    (total, currency)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(qty: i32) -> HoldItemRequest {
        HoldItemRequest {
            ticket_type_id: Uuid::new_v4(),
            quantity: qty,
        }
    }

    #[test]
    fn rejects_empty_items() {
        assert_eq!(
            validate_hold_items(&[], 10),
            Err(HoldValidationError::EmptyItems)
        );
    }

    #[test]
    fn rejects_zero_and_negative_quantity() {
        assert_eq!(
            validate_hold_items(&[item(0)], 10),
            Err(HoldValidationError::InvalidQuantity)
        );
        assert_eq!(
            validate_hold_items(&[item(-1)], 10),
            Err(HoldValidationError::InvalidQuantity)
        );
    }

    #[test]
    fn rejects_over_limit_and_duplicates() {
        assert_eq!(
            validate_hold_items(&[item(6), item(5)], 10),
            Err(HoldValidationError::OverLimit)
        );
        let same = Uuid::new_v4();
        assert_eq!(
            validate_hold_items(
                &[
                    HoldItemRequest {
                        ticket_type_id: same,
                        quantity: 1
                    },
                    HoldItemRequest {
                        ticket_type_id: same,
                        quantity: 1
                    }
                ],
                10
            ),
            Err(HoldValidationError::DuplicateTicketType)
        );
    }

    #[test]
    fn accepts_valid_multi_type_hold() {
        assert_eq!(validate_hold_items(&[item(2), item(3)], 10), Ok(()));
    }
}
