use chrono::Utc;
use metrics::counter;
use serde::Deserialize;
use serde_json::json;
use sqlx::FromRow;
use uuid::Uuid;

use crate::adapters::postgres;
use crate::domain::code;
use crate::domain::message::EventEnvelope;
use crate::error::CodedError;
use crate::state::AppState;

#[derive(Debug, Clone, Deserialize)]
pub struct OrderItem {
    pub ticket_type_id: Uuid,
    pub quantity: i32,
}

#[derive(Debug, Clone, Deserialize, Default)]
pub struct Recipient {
    #[serde(default)]
    pub email: String,
    #[serde(default)]
    pub phone: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct OrderPaidData {
    pub order_id: Uuid,
    pub event_id: Uuid,
    #[serde(default)]
    pub buyer_user_id: Option<Uuid>,
    pub items: Vec<OrderItem>,
    #[serde(default)]
    pub recipient: Option<Recipient>,
}

#[derive(Debug, PartialEq, Eq)]
pub enum IssueOutcome {
    Issued(usize),
    SkippedCancelled,
    Duplicate,
}

#[derive(Debug, FromRow)]
struct IssuedTicketRow {
    ticket_id: Uuid,
    code: String,
    ticket_type_id: Uuid,
    seat_no: i32,
}

const CODE_ATTEMPTS: usize = 20;

pub async fn handle_order_paid(
    state: &AppState,
    message_id: Uuid,
    request_id: Option<Uuid>,
    data: OrderPaidData,
) -> Result<IssueOutcome, CodedError> {
    handle_order_paid_with_generator(state, message_id, request_id, data, code::generate).await
}

#[doc(hidden)]
pub async fn handle_order_paid_with_generator<F>(
    state: &AppState,
    message_id: Uuid,
    request_id: Option<Uuid>,
    data: OrderPaidData,
    mut next_code: F,
) -> Result<IssueOutcome, CodedError>
where
    F: FnMut() -> String,
{
    let mut tx = state.pool.begin().await.map_err(db_error)?;
    if !postgres::insert_inbox(&mut tx, message_id, "ticketing.order_paid_consumer")
        .await
        .map_err(db_error)?
    {
        tx.rollback().await.map_err(db_error)?;
        counter!("inbox_duplicates_total", "consumer" => "ticketing.order_paid_consumer")
            .increment(1);
        return Ok(IssueOutcome::Duplicate);
    }

    let cancelled: bool = sqlx::query_scalar(
        "SELECT EXISTS (SELECT 1 FROM cancelled_events WHERE event_id = $1) \
         OR EXISTS (SELECT 1 FROM cancelled_orders WHERE order_id = $2)",
    )
    .bind(data.event_id)
    .bind(data.order_id)
    .fetch_one(&mut *tx)
    .await
    .map_err(db_error)?;

    let recipient = data.recipient.clone().unwrap_or_default();
    if cancelled {
        sqlx::query(
            "INSERT INTO orders (order_id, event_id, status, buyer_user_id, recipient_phone, recipient_email) \
             VALUES ($1, $2, 'cancelled', $3, $4, $5) \
             ON CONFLICT (order_id) DO UPDATE SET status = 'cancelled', updated_at = now()",
        )
        .bind(data.order_id)
        .bind(data.event_id)
        .bind(data.buyer_user_id)
        .bind(&recipient.phone)
        .bind(&recipient.email)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
        tx.commit().await.map_err(db_error)?;
        return Ok(IssueOutcome::SkippedCancelled);
    }

    sqlx::query(
        "INSERT INTO orders (order_id, event_id, status, buyer_user_id, recipient_phone, recipient_email) \
         VALUES ($1, $2, 'paid', $3, $4, $5) \
         ON CONFLICT (order_id) DO UPDATE SET event_id = EXCLUDED.event_id, \
         buyer_user_id = COALESCE(EXCLUDED.buyer_user_id, orders.buyer_user_id), \
         recipient_phone = EXCLUDED.recipient_phone, \
         recipient_email = EXCLUDED.recipient_email, \
         status = CASE WHEN orders.status = 'cancelled' THEN 'cancelled' ELSE 'paid' END, \
         updated_at = now()",
    )
    .bind(data.order_id)
    .bind(data.event_id)
    .bind(data.buyer_user_id)
    .bind(&recipient.phone)
    .bind(&recipient.email)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;

    let order_status: String = sqlx::query_scalar("SELECT status FROM orders WHERE order_id = $1")
        .bind(data.order_id)
        .fetch_one(&mut *tx)
        .await
        .map_err(db_error)?;
    if order_status == "cancelled" {
        tx.commit().await.map_err(db_error)?;
        return Ok(IssueOutcome::SkippedCancelled);
    }

    let mut issued_count = 0usize;
    for item in &data.items {
        if item.quantity <= 0 {
            continue;
        }
        sqlx::query(
            "INSERT INTO order_items (order_id, ticket_type_id, quantity) VALUES ($1, $2, $3) \
             ON CONFLICT (order_id, ticket_type_id) DO NOTHING",
        )
        .bind(data.order_id)
        .bind(item.ticket_type_id)
        .bind(item.quantity)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;

        for seat_no in 1..=item.quantity {
            let exists: bool = sqlx::query_scalar(
                "SELECT EXISTS (SELECT 1 FROM tickets WHERE order_id = $1 AND ticket_type_id = $2 AND seat_no = $3)",
            )
            .bind(data.order_id)
            .bind(item.ticket_type_id)
            .bind(seat_no)
            .fetch_one(&mut *tx)
            .await
            .map_err(db_error)?;
            if exists {
                continue;
            }
            let mut inserted = false;
            for _ in 0..CODE_ATTEMPTS {
                let ticket_id = Uuid::new_v4();
                let ticket_code = next_code();
                let row: Option<Uuid> = sqlx::query_scalar(
                    "INSERT INTO tickets \
                     (ticket_id, order_id, event_id, ticket_type_id, seat_no, code, status) \
                     VALUES ($1, $2, $3, $4, $5, $6, 'valid') \
                     ON CONFLICT DO NOTHING RETURNING ticket_id",
                )
                .bind(ticket_id)
                .bind(data.order_id)
                .bind(data.event_id)
                .bind(item.ticket_type_id)
                .bind(seat_no)
                .bind(&ticket_code)
                .fetch_optional(&mut *tx)
                .await
                .map_err(db_error)?;
                if row.is_some() {
                    issued_count += 1;
                    inserted = true;
                    break;
                }
                let seat_exists: bool = sqlx::query_scalar(
                    "SELECT EXISTS (SELECT 1 FROM tickets WHERE order_id = $1 AND ticket_type_id = $2 AND seat_no = $3)",
                )
                .bind(data.order_id)
                .bind(item.ticket_type_id)
                .bind(seat_no)
                .fetch_one(&mut *tx)
                .await
                .map_err(db_error)?;
                if seat_exists {
                    inserted = true;
                    break;
                }
            }
            if !inserted {
                return Err(CodedError::internal(
                    "could not generate a unique ticket code",
                ));
            }
        }
    }

    if issued_count > 0 {
        let rows = sqlx::query_as::<_, IssuedTicketRow>(
            "SELECT ticket_id, code, ticket_type_id, seat_no FROM tickets \
             WHERE order_id = $1 ORDER BY ticket_type_id, seat_no",
        )
        .bind(data.order_id)
        .fetch_all(&mut *tx)
        .await
        .map_err(db_error)?;
        let tickets: Vec<serde_json::Value> = rows
            .into_iter()
            .map(|row| {
                json!({
                    "ticket_id": row.ticket_id,
                    "code": row.code,
                    "ticket_type_id": row.ticket_type_id,
                    "seat_no": row.seat_no,
                })
            })
            .collect();
        let mut issued_data = json!({
            "order_id": data.order_id,
            "event_id": data.event_id,
            "tickets": tickets,
        });
        if let Some(recipient) = &data.recipient {
            issued_data["recipient"] = json!({
                "email": recipient.email,
                "phone": recipient.phone,
            });
        }
        let envelope = EventEnvelope::new(
            "tickets.issued",
            data.order_id.to_string(),
            Some(1),
            request_id,
            issued_data,
        );
        let headers = json!({ "request_id": request_id.map(|id| id.to_string()) });
        let payload = serde_json::to_value(&envelope)
            .map_err(|error| CodedError::internal(format!("serialize tickets.issued: {error}")))?;
        postgres::insert_outbox(&mut tx, "tickets.issued", &payload, &headers)
            .await
            .map_err(db_error)?;
        counter!("domain_tickets_total", "action" => "issued").increment(issued_count as u64);
    }

    tx.commit().await.map_err(db_error)?;
    tracing::debug!(order_id = %data.order_id, issued = issued_count, at = %Utc::now(), "order paid processed");
    Ok(IssueOutcome::Issued(issued_count))
}

fn db_error(error: sqlx::Error) -> CodedError {
    tracing::error!(error = %error, "database error while issuing tickets");
    CodedError::internal("database error")
}
