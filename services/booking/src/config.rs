use std::net::SocketAddr;

use anyhow::{bail, Context, Result};

#[derive(Debug, Clone)]
pub struct Config {
    pub http_addr: SocketAddr,
    pub database_url: String,
    pub redis_url: String,
    pub rabbitmq_url: String,
    pub rabbitmq_exchange: String,
    pub rabbitmq_queue: String,
    pub rabbitmq_consumer_tag: String,
    pub rabbitmq_dlq_exchange: String,
    pub rabbitmq_dlq_queue: String,
    pub rabbitmq_dlq_routing_key: String,
    pub rabbitmq_max_attempts: u32,
    pub hold_ttl_seconds: i64,
    pub max_tickets_per_hold: i32,
    pub idempotency_ttl_hours: i64,
    pub outbox_poll_ms: u64,
    pub expiry_poll_ms: u64,
    pub holder_id_key: [u8; 32],
    pub auth_disabled: bool,
    pub auth_jwks_url: Option<String>,
    pub auth_jwt_hmac_secret: Option<String>,
    pub auth_issuer: Option<String>,
}

impl Config {
    pub fn from_env() -> Result<Self> {
        let http_addr = env_or("BOOKING_HTTP_ADDR", "0.0.0.0:8080")
            .parse()
            .context("BOOKING_HTTP_ADDR must be a socket address")?;
        let database_url = required("DATABASE_URL")?;
        let redis_url = required("REDIS_URL")?;
        let rabbitmq_url = required("RABBITMQ_URL")?;
        let holder_id_key = parse_key("HOLDER_ID_ENCRYPTION_KEY")?;

        let auth_disabled = parse_bool("AUTH_DISABLED", false)?;
        let auth_jwks_url = optional("AUTH_JWKS_URL");
        let auth_jwt_hmac_secret = optional("AUTH_JWT_HMAC_SECRET");
        let auth_issuer = optional("AUTH_ISSUER");

        if !auth_disabled && auth_jwks_url.is_none() && auth_jwt_hmac_secret.is_none() {
            bail!("AUTH_JWKS_URL or AUTH_JWT_HMAC_SECRET is required unless AUTH_DISABLED=true");
        }

        Ok(Self {
            http_addr,
            database_url,
            redis_url,
            rabbitmq_url,
            rabbitmq_exchange: env_or("RABBITMQ_EXCHANGE", ".events"),
            rabbitmq_queue: env_or("RABBITMQ_BOOKING_QUEUE", "booking.inbox"),
            rabbitmq_consumer_tag: env_or("RABBITMQ_CONSUMER_TAG", "booking"),
            rabbitmq_dlq_exchange: env_or("RABBITMQ_DLQ_EXCHANGE", ".booking"),
            rabbitmq_dlq_queue: env_or("RABBITMQ_DLQ_QUEUE", ".booking.dlq"),
            rabbitmq_dlq_routing_key: env_or("RABBITMQ_DLQ_ROUTING_KEY", "booking.dlq"),
            rabbitmq_max_attempts: parse_u32("RABBITMQ_MAX_ATTEMPTS", 5)?,
            hold_ttl_seconds: parse_i64("HOLD_TTL_SECONDS", 600)?,
            max_tickets_per_hold: parse_i32("MAX_TICKETS_PER_HOLD", 10)?,
            idempotency_ttl_hours: parse_i64("IDEMPOTENCY_TTL_HOURS", 24)?,
            outbox_poll_ms: parse_u64("OUTBOX_POLL_MS", 500)?,
            expiry_poll_ms: parse_u64("EXPIRY_POLL_MS", 5000)?,
            holder_id_key,
            auth_disabled,
            auth_jwks_url,
            auth_jwt_hmac_secret,
            auth_issuer,
        })
    }

    pub fn validate(&self) -> Result<()> {
        if self.hold_ttl_seconds <= 0 {
            bail!("HOLD_TTL_SECONDS must be positive");
        }
        if self.max_tickets_per_hold <= 0 {
            bail!("MAX_TICKETS_PER_HOLD must be positive");
        }
        if self.idempotency_ttl_hours <= 0 {
            bail!("IDEMPOTENCY_TTL_HOURS must be positive");
        }
        if self.rabbitmq_max_attempts == 0 {
            bail!("RABBITMQ_MAX_ATTEMPTS must be positive");
        }
        Ok(())
    }
}

fn parse_key(name: &str) -> Result<[u8; 32]> {
    let value = required(name)?;
    let bytes = hex::decode(value.trim()).with_context(|| format!("{name} must be hex"))?;
    if bytes.len() != 32 {
        bail!("{name} must decode to 32 bytes");
    }
    let mut key = [0u8; 32];
    key.copy_from_slice(&bytes);
    Ok(key)
}

fn required(name: &str) -> Result<String> {
    match std::env::var(name) {
        Ok(value) if !value.trim().is_empty() => Ok(value),
        _ => bail!("{name} is required"),
    }
}

fn optional(name: &str) -> Option<String> {
    std::env::var(name)
        .ok()
        .filter(|value| !value.trim().is_empty())
}

fn env_or(name: &str, default: &str) -> String {
    optional(name).unwrap_or_else(|| default.to_string())
}

fn parse_bool(name: &str, default: bool) -> Result<bool> {
    match optional(name) {
        None => Ok(default),
        Some(value) => match value.to_ascii_lowercase().as_str() {
            "1" | "true" | "yes" => Ok(true),
            "0" | "false" | "no" => Ok(false),
            _ => bail!("{name} must be a boolean"),
        },
    }
}

fn parse_i64(name: &str, default: i64) -> Result<i64> {
    match optional(name) {
        None => Ok(default),
        Some(value) => value
            .parse()
            .with_context(|| format!("{name} must be an integer")),
    }
}

fn parse_i32(name: &str, default: i32) -> Result<i32> {
    match optional(name) {
        None => Ok(default),
        Some(value) => value
            .parse()
            .with_context(|| format!("{name} must be an integer")),
    }
}

fn parse_u32(name: &str, default: u32) -> Result<u32> {
    match optional(name) {
        None => Ok(default),
        Some(value) => value
            .parse()
            .with_context(|| format!("{name} must be a positive integer")),
    }
}

fn parse_u64(name: &str, default: u64) -> Result<u64> {
    match optional(name) {
        None => Ok(default),
        Some(value) => value
            .parse()
            .with_context(|| format!("{name} must be a positive integer")),
    }
}
