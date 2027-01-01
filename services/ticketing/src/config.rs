use std::net::SocketAddr;

use anyhow::{bail, Context, Result};

#[derive(Debug, Clone)]
pub struct Config {
    pub http_addr: SocketAddr,
    pub database_url: String,
    pub rabbitmq_url: String,
    pub rabbitmq_exchange: String,
    pub rabbitmq_queue: String,
    pub rabbitmq_consumer_tag: String,
    pub rabbitmq_dlq_exchange: String,
    pub rabbitmq_dlq_queue: String,
    pub rabbitmq_dlq_routing_key: String,
    pub rabbitmq_max_attempts: u32,
    pub outbox_poll_ms: u64,
    pub auth_disabled: bool,
    pub auth_jwks_url: Option<String>,
    pub auth_jwt_hmac_secret: Option<String>,
    pub auth_issuer: Option<String>,
    pub ticket_hmac_secret: Option<String>,
    pub checkin_rate_limit_max: u64,
    pub checkin_rate_limit_window_secs: i64,
}

impl Config {
    pub fn from_env() -> Result<Self> {
        let http_addr = env_or("TICKETING_HTTP_ADDR", "0.0.0.0:8080")
            .parse()
            .context("TICKETING_HTTP_ADDR must be a socket address")?;
        let auth_disabled = parse_bool("AUTH_DISABLED", false)?;
        let auth_jwks_url = optional("AUTH_JWKS_URL");
        let auth_jwt_hmac_secret = optional("AUTH_JWT_HMAC_SECRET");
        if !auth_disabled && auth_jwks_url.is_none() && auth_jwt_hmac_secret.is_none() {
            bail!("AUTH_JWKS_URL or AUTH_JWT_HMAC_SECRET is required unless AUTH_DISABLED=true");
        }
        Ok(Self {
            http_addr,
            database_url: required("DATABASE_URL")?,
            rabbitmq_url: required("RABBITMQ_URL")?,
            rabbitmq_exchange: env_or("RABBITMQ_EXCHANGE", ".events"),
            rabbitmq_queue: env_or("RABBITMQ_TICKETING_QUEUE", "ticketing.inbox"),
            rabbitmq_consumer_tag: env_or("RABBITMQ_CONSUMER_TAG", "ticketing"),
            rabbitmq_dlq_exchange: env_or("RABBITMQ_DLQ_EXCHANGE", ".ticketing"),
            rabbitmq_dlq_queue: env_or("RABBITMQ_DLQ_QUEUE", ".ticketing.dlq"),
            rabbitmq_dlq_routing_key: env_or("RABBITMQ_DLQ_ROUTING_KEY", "ticketing.dlq"),
            rabbitmq_max_attempts: parse_u32("RABBITMQ_MAX_ATTEMPTS", 5)?,
            outbox_poll_ms: parse_u64("OUTBOX_POLL_MS", 500)?,
            auth_disabled,
            auth_jwks_url,
            auth_jwt_hmac_secret,
            auth_issuer: optional("AUTH_ISSUER"),
            ticket_hmac_secret: optional("TICKET_LINK_HMAC_SECRET"),
            checkin_rate_limit_max: parse_u64("CHECKIN_RATE_LIMIT_MAX", 10)?,
            checkin_rate_limit_window_secs: parse_u64("CHECKIN_RATE_LIMIT_WINDOW_SECS", 60)? as i64,
        })
    }

    pub fn validate(&self) -> Result<()> {
        if self.outbox_poll_ms == 0 {
            bail!("OUTBOX_POLL_MS must be positive");
        }
        if self.checkin_rate_limit_max == 0 {
            bail!("CHECKIN_RATE_LIMIT_MAX must be positive");
        }
        if self.checkin_rate_limit_window_secs <= 0 {
            bail!("CHECKIN_RATE_LIMIT_WINDOW_SECS must be positive");
        }
        if self.rabbitmq_max_attempts == 0 {
            bail!("RABBITMQ_MAX_ATTEMPTS must be positive");
        }
        Ok(())
    }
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

fn parse_u64(name: &str, default: u64) -> Result<u64> {
    match optional(name) {
        None => Ok(default),
        Some(value) => value
            .parse()
            .with_context(|| format!("{name} must be a positive integer")),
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
