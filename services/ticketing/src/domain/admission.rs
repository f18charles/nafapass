use chrono::{DateTime, Utc};
use uuid::Uuid;

use crate::domain::ticket::{Ticket, TicketStatus};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AdmissionDecision {
    Admitted,
    AlreadyUsed { used_at: Option<DateTime<Utc>> },
    Invalid,
    Void,
}

/// Decide the admission outcome for a ticket looked up by code.
pub fn decide(ticket: Option<&Ticket>, event_id: Uuid) -> AdmissionDecision {
    let Some(ticket) = ticket else {
        return AdmissionDecision::Invalid;
    };
    if ticket.event_id != event_id {
        return AdmissionDecision::Invalid;
    }
    match ticket.status {
        TicketStatus::Valid => AdmissionDecision::Admitted,
        TicketStatus::Used => AdmissionDecision::AlreadyUsed {
            used_at: ticket.used_at,
        },
        TicketStatus::Void => AdmissionDecision::Void,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ticket(status: TicketStatus, event_id: Uuid, used_at: Option<DateTime<Utc>>) -> Ticket {
        Ticket {
            ticket_id: Uuid::new_v4(),
            order_id: Uuid::new_v4(),
            event_id,
            ticket_type_id: Uuid::new_v4(),
            seat_no: 1,
            code: "ABCDEFGHJKLM".to_string(),
            status,
            used_at,
            voided_at: None,
            flagged_for_admin: false,
        }
    }

    #[test]
    fn missing_ticket_is_invalid() {
        let event_id = Uuid::new_v4();
        assert_eq!(decide(None, event_id), AdmissionDecision::Invalid);
    }

    #[test]
    fn other_event_ticket_is_invalid() {
        let event_id = Uuid::new_v4();
        let other = ticket(TicketStatus::Valid, Uuid::new_v4(), None);
        assert_eq!(decide(Some(&other), event_id), AdmissionDecision::Invalid);
    }

    #[test]
    fn valid_ticket_is_admitted() {
        let event_id = Uuid::new_v4();
        let valid = ticket(TicketStatus::Valid, event_id, None);
        assert_eq!(decide(Some(&valid), event_id), AdmissionDecision::Admitted);
    }

    #[test]
    fn used_ticket_returns_first_use_time() {
        let event_id = Uuid::new_v4();
        let used_at = Utc::now();
        let used = ticket(TicketStatus::Used, event_id, Some(used_at));
        assert_eq!(
            decide(Some(&used), event_id),
            AdmissionDecision::AlreadyUsed {
                used_at: Some(used_at)
            }
        );
    }

    #[test]
    fn void_ticket_returns_void() {
        let event_id = Uuid::new_v4();
        let void = ticket(TicketStatus::Void, event_id, None);
        assert_eq!(decide(Some(&void), event_id), AdmissionDecision::Void);
    }
}
