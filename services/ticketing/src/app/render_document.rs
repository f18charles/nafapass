use chrono::{DateTime, SecondsFormat, Utc};
use hmac::{Hmac, Mac};
use sha2::Sha256;
use sqlx::FromRow;
use uuid::Uuid;

use crate::adapters::qr;
use crate::error::{AppError, CodedError};
use crate::state::AppState;

pub const TEMPLATE_VERSION: &str = "v1";
const TEMPLATE: &str = include_str!("../../templates/ticket_v1.html");

type HmacSha256 = Hmac<Sha256>;

#[derive(Debug, Clone, FromRow)]
struct TicketDocumentRow {
    ticket_id: Uuid,
    event_id: Uuid,
    seat_no: i32,
    code: String,
    status: String,
    event_name: Option<String>,
    venue_name: Option<String>,
    starts_at: Option<DateTime<Utc>>,
    ends_at: Option<DateTime<Utc>>,
}

#[derive(Debug, Clone)]
pub struct TicketDocument {
    pub ticket_id: Uuid,
    pub event_id: Uuid,
    pub seat_no: i32,
    pub code: String,
    pub status: String,
    pub event_name: String,
    pub venue_name: String,
    pub starts_at: Option<DateTime<Utc>>,
    pub ends_at: Option<DateTime<Utc>>,
}

pub fn escape_html(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for c in input.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            other => out.push(other),
        }
    }
    out
}

fn format_optional_time(value: Option<DateTime<Utc>>) -> String {
    value
        .map(|t| t.to_rfc3339_opts(SecondsFormat::Secs, true))
        .unwrap_or_else(|| "TBA".to_string())
}

impl TicketDocument {
    pub fn render_html(&self) -> Result<String, CodedError> {
        let qr_svg = qr::render_svg(&self.code)?;
        let html = TEMPLATE
            .replace("{{event_name}}", &escape_html(&self.event_name))
            .replace("{{venue_name}}", &escape_html(&self.venue_name))
            .replace(
                "{{starts_at}}",
                &escape_html(&format_optional_time(self.starts_at)),
            )
            .replace(
                "{{ends_at}}",
                &escape_html(&format_optional_time(self.ends_at)),
            )
            .replace("{{seat_no}}", &escape_html(&self.seat_no.to_string()))
            .replace("{{ticket_status}}", &escape_html(&self.status))
            .replace("{{ticket_code}}", &escape_html(&self.code))
            .replace("{{qr_svg}}", &qr_svg)
            .replace("{{template_version}}", TEMPLATE_VERSION);
        Ok(html)
    }
}

pub async fn load(state: &AppState, ticket_id: Uuid) -> Result<TicketDocument, CodedError> {
    let row = sqlx::query_as::<_, TicketDocumentRow>(
        "SELECT t.ticket_id, t.event_id, t.seat_no, t.code, t.status, \
                e.name AS event_name, e.venue_name, e.starts_at, e.ends_at \
         FROM tickets t LEFT JOIN events e ON e.event_id = t.event_id \
         WHERE t.ticket_id = $1",
    )
    .bind(ticket_id)
    .fetch_optional(&state.pool)
    .await
    .map_err(|error| {
        tracing::error!(error = %error, "failed to load ticket document");
        CodedError::internal("database error")
    })?;
    let Some(row) = row else {
        return Err(AppError::with_code("ticketing.not_found").not_found("ticket not found"));
    };
    Ok(TicketDocument {
        ticket_id: row.ticket_id,
        event_id: row.event_id,
        seat_no: row.seat_no,
        code: row.code,
        status: row.status,
        event_name: row.event_name.unwrap_or_default(),
        venue_name: row.venue_name.unwrap_or_default(),
        starts_at: row.starts_at,
        ends_at: row.ends_at,
    })
}

/// Create a signed buyer link token for a ticket.
pub fn sign_ticket_token(ticket_id: Uuid, secret: &str) -> String {
    let mut mac =
        HmacSha256::new_from_slice(secret.as_bytes()).expect("HMAC accepts keys of any length");
    mac.update(ticket_id.to_string().as_bytes());
    hex::encode(mac.finalize().into_bytes())
}

/// Create a signed, expiring order link token for a buyer.
pub fn sign_order_token(order_id: Uuid, secret: &str, expires_at: i64) -> String {
    let mut mac =
        HmacSha256::new_from_slice(secret.as_bytes()).expect("HMAC accepts keys of any length");
    mac.update(format!("{order_id}:{expires_at}").as_bytes());
    format!("{expires_at}.{}", hex::encode(mac.finalize().into_bytes()))
}

/// Verify a signed order link token and its expiry.
pub fn verify_order_token(order_id: Uuid, token: &str, secret: &str, now: i64) -> bool {
    let Some((expires_text, signature)) = token.trim().split_once('.') else {
        return false;
    };
    let Ok(expires_at) = expires_text.parse::<i64>() else {
        return false;
    };
    if expires_at <= now {
        return false;
    }
    let Ok(mut mac) = HmacSha256::new_from_slice(secret.as_bytes()) else {
        return false;
    };
    mac.update(format!("{order_id}:{expires_at}").as_bytes());
    let Ok(provided) = hex::decode(signature) else {
        return false;
    };
    mac.verify_slice(&provided).is_ok()
}

/// Verify a buyer link token in constant time.
pub fn verify_ticket_token(ticket_id: Uuid, token: &str, secret: &str) -> bool {
    let Ok(mut mac) = HmacSha256::new_from_slice(secret.as_bytes()) else {
        return false;
    };
    mac.update(ticket_id.to_string().as_bytes());
    let Ok(provided) = hex::decode(token.trim()) else {
        return false;
    };
    mac.verify_slice(&provided).is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn document() -> TicketDocument {
        let start = DateTime::parse_from_rfc3339("2026-12-31T18:00:00Z")
            .unwrap()
            .with_timezone(&Utc);
        TicketDocument {
            ticket_id: Uuid::new_v4(),
            event_id: Uuid::new_v4(),
            seat_no: 3,
            code: "ABCDEFGHJKLM".to_string(),
            status: "valid".to_string(),
            event_name: "<script>alert(1)</script> & Concert".to_string(),
            venue_name: "Main <Hall>".to_string(),
            starts_at: Some(start),
            ends_at: Some(start + chrono::Duration::hours(2)),
        }
    }

    #[test]
    fn escapes_html_in_names() {
        assert_eq!(
            escape_html("<b>\"Tom\" & 'Jerry'</b>"),
            "&lt;b&gt;&quot;Tom&quot; &amp; &#39;Jerry&#39;&lt;/b&gt;"
        );
    }

    #[test]
    fn render_escapes_event_and_venue_names() {
        let html = document().render_html().expect("render");
        assert!(!html.contains("<script>"));
        assert!(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        assert!(html.contains("Main &lt;Hall&gt;"));
        assert!(html.contains("<svg"));
        assert!(html.contains("ABCDEFGHJKLM"));
        assert!(html.contains("v1"));
    }

    #[test]
    fn renders_updated_times_when_changed() {
        let mut doc = document();
        let original = doc.render_html().unwrap();
        doc.starts_at = doc.starts_at.map(|value| value + chrono::Duration::days(1));
        let updated = doc.render_html().unwrap();
        assert_ne!(original, updated);
    }

    #[test]
    fn signed_tokens_verify_and_reject_tampering() {
        let ticket_id = Uuid::new_v4();
        let token = sign_ticket_token(ticket_id, "secret");
        assert!(verify_ticket_token(ticket_id, &token, "secret"));
        assert!(!verify_ticket_token(ticket_id, &token, "other"));
        assert!(!verify_ticket_token(Uuid::new_v4(), &token, "secret"));
        assert!(!verify_ticket_token(ticket_id, "not-hex", "secret"));
    }
}
