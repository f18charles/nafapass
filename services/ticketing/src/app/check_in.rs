use chrono::{DateTime, Duration, Utc};
use metrics::counter;
use serde::Serialize;
use sqlx::FromRow;
use uuid::Uuid;

use crate::domain::admission::{decide, AdmissionDecision};
use crate::domain::code;
use crate::domain::ticket::{Ticket, TicketStatus};
use crate::error::{AppError, CodedError};
use crate::state::AppState;

#[derive(Debug, Clone)]
pub struct CheckInInput {
    pub code: String,
    pub event_id: Uuid,
    pub idempotency_key: String,
    pub request_hash: Vec<u8>,
    pub staff_id: Uuid,
    pub client_ip: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct CheckInResponse {
    pub status: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub scanned_at: Option<DateTime<Utc>>,
}

#[derive(Debug, FromRow)]
struct CheckInRow {
    request_hash: Vec<u8>,
    result: String,
    used_at: Option<DateTime<Utc>>,
}

#[derive(Debug, FromRow)]
struct TicketRow {
    ticket_id: Uuid,
    order_id: Uuid,
    event_id: Uuid,
    ticket_type_id: Uuid,
    seat_no: i32,
    code: String,
    status: String,
    used_at: Option<DateTime<Utc>>,
    voided_at: Option<DateTime<Utc>>,
    flagged_for_admin: bool,
}

impl TicketRow {
    fn into_ticket(self) -> Ticket {
        Ticket {
            ticket_id: self.ticket_id,
            order_id: self.order_id,
            event_id: self.event_id,
            ticket_type_id: self.ticket_type_id,
            seat_no: self.seat_no,
            code: self.code,
            status: TicketStatus::parse(&self.status).unwrap_or(TicketStatus::Void),
            used_at: self.used_at,
            voided_at: self.voided_at,
            flagged_for_admin: self.flagged_for_admin,
        }
    }
}

fn replay(row: CheckInRow, request_hash: &[u8]) -> Result<CheckInResponse, CodedError> {
    if row.request_hash != request_hash {
        return Err(AppError::with_code("ticketing.idempotency_conflict")
            .conflict("idempotency key was already used with a different check-in request"));
    }
    Ok(CheckInResponse {
        status: row.result,
        scanned_at: row.used_at,
    })
}

pub async fn check_in(
    state: &AppState,
    input: CheckInInput,
) -> Result<CheckInResponse, CodedError> {
    if !is_assigned(state, input.staff_id, input.event_id).await? {
        return Err(AppError::with_code("ticketing.staff_not_assigned")
            .forbidden("staff member is not assigned to this event"));
    }

    if let Some(existing) = load_existing(&state.pool, &input.idempotency_key).await? {
        return replay(existing, &input.request_hash);
    }

    enforce_rate_limit(state, input.staff_id, &input.client_ip).await?;

    let normalized = code::normalize(&input.code);
    let mut tx = state.pool.begin().await.map_err(db_error)?;
    sqlx::query("SELECT pg_advisory_xact_lock(hashtext($1))")
        .bind(&input.idempotency_key)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    if let Some(existing) = load_existing_tx(&mut tx, &input.idempotency_key).await? {
        tx.rollback().await.map_err(db_error)?;
        return replay(existing, &input.request_hash);
    }

    let ticket_row = if code::valid_format(&normalized) {
        sqlx::query_as::<_, TicketRow>(
            "SELECT ticket_id, order_id, event_id, ticket_type_id, seat_no, code, \
             status, used_at, voided_at, flagged_for_admin FROM tickets WHERE code = $1",
        )
        .bind(&normalized)
        .fetch_optional(&mut *tx)
        .await
        .map_err(db_error)?
    } else {
        None
    };
    let ticket = ticket_row.map(TicketRow::into_ticket);
    let decision = decide(ticket.as_ref(), input.event_id);

    let (status, used_at, ticket_id): (String, Option<DateTime<Utc>>, Option<Uuid>) = match decision
    {
        AdmissionDecision::Admitted => {
            let ticket = ticket.expect("admitted decision has ticket");
            let updated: Option<DateTime<Utc>> = sqlx::query_scalar(
                "UPDATE tickets SET status = 'used', used_at = now(), updated_at = now() \
                 WHERE ticket_id = $1 AND status = 'valid' RETURNING used_at",
            )
            .bind(ticket.ticket_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(db_error)?;
            match updated {
                Some(used_at) => (
                    "admitted".to_string(),
                    Some(used_at),
                    Some(ticket.ticket_id),
                ),
                None => {
                    let latest = sqlx::query_as::<_, TicketRow>(
                        "SELECT ticket_id, order_id, event_id, ticket_type_id, seat_no, code, \
                         status, used_at, voided_at, flagged_for_admin FROM tickets WHERE ticket_id = $1",
                    )
                    .bind(ticket.ticket_id)
                    .fetch_optional(&mut *tx)
                    .await
                    .map_err(db_error)?;
                    match latest {
                        Some(row) if row.status == "used" => {
                            ("already_used".to_string(), row.used_at, Some(row.ticket_id))
                        }
                        Some(row) if row.status == "void" => {
                            ("void".to_string(), None, Some(row.ticket_id))
                        }
                        _ => ("invalid".to_string(), None, None),
                    }
                }
            }
        }
        AdmissionDecision::AlreadyUsed { used_at } => (
            "already_used".to_string(),
            used_at,
            ticket.as_ref().map(|item| item.ticket_id),
        ),
        AdmissionDecision::Void => (
            "void".to_string(),
            None,
            ticket.as_ref().map(|item| item.ticket_id),
        ),
        AdmissionDecision::Invalid => ("invalid".to_string(), None, None),
    };

    sqlx::query(
        "INSERT INTO check_ins \
         (idempotency_key, request_hash, ticket_id, event_id, code, staff_id, client_ip, \
          result, used_at) \
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)",
    )
    .bind(&input.idempotency_key)
    .bind(&input.request_hash)
    .bind(ticket_id)
    .bind(input.event_id)
    .bind(&normalized)
    .bind(input.staff_id)
    .bind(&input.client_ip)
    .bind(&status)
    .bind(used_at)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;

    tx.commit().await.map_err(db_error)?;

    counter!(
        "check_in_total",
        "result" => status.clone()
    )
    .increment(1);
    Ok(CheckInResponse {
        status,
        scanned_at: used_at,
    })
}

async fn enforce_rate_limit(
    state: &AppState,
    staff_id: Uuid,
    client_ip: &str,
) -> Result<(), CodedError> {
    let cutoff = Utc::now() - Duration::seconds(state.config.checkin_rate_limit_window_secs);
    let count: i64 = sqlx::query_scalar(
        "SELECT COUNT(*)::bigint FROM check_ins \
         WHERE (staff_id = $1 OR (client_ip <> '' AND client_ip = $2)) \
         AND result IN ('invalid', 'void') AND scanned_at >= $3",
    )
    .bind(staff_id)
    .bind(client_ip)
    .bind(cutoff)
    .fetch_one(&state.pool)
    .await
    .map_err(db_error)?;
    if count >= state.config.checkin_rate_limit_max as i64 {
        tracing::warn!(staff_id = %staff_id, client_ip, "check-in rate limited");
        return Err(AppError::with_code("ticketing.rate_limited")
            .rate_limited("too many wrong check-in attempts; wait and try again"));
    }
    Ok(())
}

pub async fn is_assigned(
    state: &AppState,
    staff_id: Uuid,
    event_id: Uuid,
) -> Result<bool, CodedError> {
    sqlx::query_scalar(
        "SELECT EXISTS (SELECT 1 FROM event_staff WHERE event_id = $1 AND user_id = $2)",
    )
    .bind(event_id)
    .bind(staff_id)
    .fetch_one(&state.pool)
    .await
    .map_err(db_error)
}

#[derive(Debug, Clone, Serialize)]
pub struct Dashboard {
    pub admitted_count: i64,
    pub denied_count: i64,
}

pub async fn gate_dashboard(
    state: &AppState,
    staff_id: Uuid,
    event_id: Uuid,
) -> Result<Dashboard, CodedError> {
    if !is_assigned(state, staff_id, event_id).await? {
        return Err(AppError::with_code("ticketing.staff_not_assigned")
            .forbidden("staff member is not assigned to this event"));
    }
    let admitted_count: i64 = sqlx::query_scalar(
        "SELECT COUNT(*)::bigint FROM tickets WHERE event_id = $1 AND status = 'used'",
    )
    .bind(event_id)
    .fetch_one(&state.pool)
    .await
    .map_err(db_error)?;
    let denied_count: i64 = sqlx::query_scalar(
        "SELECT COUNT(*)::bigint FROM check_ins \
         WHERE event_id = $1 AND result IN ('already_used', 'invalid', 'void')",
    )
    .bind(event_id)
    .fetch_one(&state.pool)
    .await
    .map_err(db_error)?;
    Ok(Dashboard {
        admitted_count,
        denied_count,
    })
}

async fn load_existing(
    pool: &sqlx::PgPool,
    idempotency_key: &str,
) -> Result<Option<CheckInRow>, CodedError> {
    sqlx::query_as::<_, CheckInRow>(
        "SELECT request_hash, result, used_at FROM check_ins WHERE idempotency_key = $1",
    )
    .bind(idempotency_key)
    .fetch_optional(pool)
    .await
    .map_err(db_error)
}

async fn load_existing_tx(
    tx: &mut sqlx::Transaction<'_, sqlx::Postgres>,
    idempotency_key: &str,
) -> Result<Option<CheckInRow>, CodedError> {
    sqlx::query_as::<_, CheckInRow>(
        "SELECT request_hash, result, used_at FROM check_ins WHERE idempotency_key = $1",
    )
    .bind(idempotency_key)
    .fetch_optional(&mut **tx)
    .await
    .map_err(db_error)
}

fn db_error(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error during check-in");
    CodedError::internal("database error")
}
