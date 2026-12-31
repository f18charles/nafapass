use serde::{Deserialize, Serialize};

use crate::error::CodedError;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TicketStatus {
    Valid,
    Used,
    Void,
}

impl TicketStatus {
    pub fn as_str(self) -> &'static str {
        match self {
            TicketStatus::Valid => "valid",
            TicketStatus::Used => "used",
            TicketStatus::Void => "void",
        }
    }

    pub fn parse(value: &str) -> Option<Self> {
        match value {
            "valid" => Some(TicketStatus::Valid),
            "used" => Some(TicketStatus::Used),
            "void" => Some(TicketStatus::Void),
            _ => None,
        }
    }
}

#[derive(Debug, Clone)]
pub struct Ticket {
    pub ticket_id: uuid::Uuid,
    pub order_id: uuid::Uuid,
    pub event_id: uuid::Uuid,
    pub ticket_type_id: uuid::Uuid,
    pub seat_no: i32,
    pub code: String,
    pub status: TicketStatus,
    pub used_at: Option<chrono::DateTime<chrono::Utc>>,
    pub voided_at: Option<chrono::DateTime<chrono::Utc>>,
    pub flagged_for_admin: bool,
}

impl Ticket {
    pub fn can_use(&self) -> bool {
        self.status == TicketStatus::Valid
    }

    pub fn void(&mut self) -> Result<bool, CodedError> {
        match self.status {
            TicketStatus::Valid => {
                self.status = TicketStatus::Void;
                Ok(true)
            }
            TicketStatus::Void => Ok(false),
            TicketStatus::Used => {
                self.flagged_for_admin = true;
                Ok(false)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use uuid::Uuid;

    fn ticket(status: TicketStatus) -> Ticket {
        Ticket {
            ticket_id: Uuid::new_v4(),
            order_id: Uuid::new_v4(),
            event_id: Uuid::new_v4(),
            ticket_type_id: Uuid::new_v4(),
            seat_no: 1,
            code: "ABCDEFGHJKLM".to_string(),
            status,
            used_at: None,
            voided_at: None,
            flagged_for_admin: false,
        }
    }

    #[test]
    fn valid_ticket_can_be_used() {
        assert!(ticket(TicketStatus::Valid).can_use());
        assert!(!ticket(TicketStatus::Used).can_use());
        assert!(!ticket(TicketStatus::Void).can_use());
    }

    #[test]
    fn voiding_valid_ticket_succeeds_once() {
        let mut valid = ticket(TicketStatus::Valid);
        assert!(valid.void().unwrap());
        assert_eq!(valid.status, TicketStatus::Void);
        assert!(!valid.void().unwrap());
    }

    #[test]
    fn voiding_used_ticket_flags_for_admin() {
        let mut used = ticket(TicketStatus::Used);
        used.used_at = Some(Utc::now());
        assert!(!used.void().unwrap());
        assert_eq!(used.status, TicketStatus::Used);
        assert!(used.flagged_for_admin);
    }
}
