use anyhow::{Context, Result};
use redis::aio::ConnectionManager;
use std::sync::Arc;
use uuid::Uuid;

use crate::domain::hold::{StoredHold, StoredHoldItem};

const HOLD_LUA: &str = include_str!("lua/hold.lua");
const RELEASE_LUA: &str = include_str!("lua/release.lua");
const CLAIM_LUA: &str = include_str!("lua/claim.lua");
const UNCLAIM_LUA: &str = include_str!("lua/unclaim.lua");
const EXPIRES_ZSET: &str = "booking:holds:expires";
const HOLD_PREFIX: &str = "booking:hold:";
const TT_PREFIX: &str = "booking:tt:";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PlaceHoldOutcome {
    Placed,
    SoldOut(Uuid),
    LimitPhone,
    LimitId,
}

pub async fn connect(redis_url: &str) -> Result<ConnectionManager> {
    let client = redis::Client::open(redis_url).context("open Redis URL")?;
    ConnectionManager::new(client)
        .await
        .context("connect to Redis")
}

pub async fn ping(conn: &mut ConnectionManager) -> Result<()> {
    let pong: String = redis::cmd("PING")
        .query_async(conn)
        .await
        .context("ping Redis")?;
    if pong != "PONG" {
        anyhow::bail!("unexpected Redis PING response: {pong}");
    }
    Ok(())
}

pub async fn place_hold(
    conn: &mut ConnectionManager,
    token: &str,
    now: i64,
    hold: &StoredHold,
) -> Result<PlaceHoldOutcome> {
    let items_json = serde_json::to_string(&hold.items)?;
    let hold_key = format!("{HOLD_PREFIX}{token}");
    let script = redis::Script::new(HOLD_LUA);
    let mut invocation = script.prepare_invoke();
    invocation
        .key(&hold_key)
        .arg(now)
        .arg(token)
        .arg(hold.event_id.to_string())
        .arg(&hold.phone)
        .arg(&hold.id_hash)
        .arg(hold.expires_at)
        .arg(items_json);

    let result: Vec<String> = invocation
        .invoke_async(conn)
        .await
        .context("invoke hold.lua")?;
    match result.first().map(String::as_str) {
        Some("ok") => Ok(PlaceHoldOutcome::Placed),
        Some("sold_out") => {
            let id = result
                .get(1)
                .and_then(|value| Uuid::parse_str(value).ok())
                .unwrap_or_default();
            Ok(PlaceHoldOutcome::SoldOut(id))
        }
        Some("limit_phone") => Ok(PlaceHoldOutcome::LimitPhone),
        Some("limit_id") => Ok(PlaceHoldOutcome::LimitId),
        other => anyhow::bail!("unexpected hold.lua result: {other:?}"),
    }
}

pub async fn release_hold(conn: &mut ConnectionManager, token: &str) -> Result<bool> {
    let hold_key = format!("{HOLD_PREFIX}{token}");
    let script = redis::Script::new(RELEASE_LUA);
    let mut invocation = script.prepare_invoke();
    invocation.key(&hold_key).arg(token);
    let result: Vec<String> = invocation
        .invoke_async(conn)
        .await
        .context("invoke release.lua")?;
    Ok(result.first().map(String::as_str) == Some("1"))
}

pub async fn purge_expired(conn: &mut ConnectionManager, now: i64) -> Result<usize> {
    let tokens: Vec<String> = redis::cmd("ZRANGEBYSCORE")
        .arg(EXPIRES_ZSET)
        .arg("-inf")
        .arg(now)
        .query_async(conn)
        .await
        .context("read expired holds")?;
    let mut released = 0;
    for token in tokens {
        if release_hold(conn, &token).await? {
            released += 1;
        }
    }
    Ok(released)
}

pub async fn release_event_holds(conn: &mut ConnectionManager, event_id: Uuid) -> Result<usize> {
    let set_key = format!("booking:event:{event_id}:holds");
    let tokens: Vec<String> = redis::cmd("SMEMBERS")
        .arg(&set_key)
        .query_async(conn)
        .await
        .context("read event holds")?;
    let mut released = 0;
    for token in tokens {
        if release_hold(conn, &token).await? {
            released += 1;
        }
    }
    Ok(released)
}

pub async fn held_count(conn: &mut ConnectionManager, ticket_type_id: Uuid) -> Result<i32> {
    let key = format!("{TT_PREFIX}{ticket_type_id}:held");
    let value: Option<i32> = redis::cmd("GET")
        .arg(key)
        .query_async(conn)
        .await
        .context("read held count")?;
    Ok(value.unwrap_or(0))
}

pub async fn get_hold(conn: &mut ConnectionManager, token: &str) -> Result<Option<StoredHold>> {
    let hold_key = format!("{HOLD_PREFIX}{token}");
    let fields: Vec<Option<String>> = redis::cmd("HMGET")
        .arg(hold_key)
        .arg("event_id")
        .arg("phone")
        .arg("id_hash")
        .arg("expires_at")
        .arg("items")
        .query_async(conn)
        .await
        .context("read hold")?;
    let Some(event_id) = fields.first().and_then(|value| value.as_deref()) else {
        return Ok(None);
    };
    let event_id = Uuid::parse_str(event_id)?;
    let expires_at = fields
        .get(3)
        .and_then(|value| value.as_deref())
        .context("missing hold expires_at")?
        .parse::<i64>()?;
    let items_json = fields
        .get(4)
        .and_then(|value| value.as_deref())
        .context("missing hold items")?;
    let items: Vec<StoredHoldItem> = serde_json::from_str(items_json)?;
    Ok(Some(StoredHold {
        event_id,
        phone: fields
            .get(1)
            .and_then(|value| value.clone())
            .unwrap_or_default(),
        id_hash: fields
            .get(2)
            .and_then(|value| value.clone())
            .unwrap_or_default(),
        expires_at,
        items,
    }))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ClaimOutcome {
    Claimed(StoredHold),
    NotFound,
    Expired,
    AlreadyClaimed,
    OwnerMismatch,
}

pub async fn claim_hold(
    conn: &mut ConnectionManager,
    token: &str,
    now: i64,
    caller_phone: &str,
    caller_id: &str,
    order_id: Uuid,
) -> Result<ClaimOutcome> {
    let hold_key = format!("{HOLD_PREFIX}{token}");
    let script = redis::Script::new(CLAIM_LUA);
    let mut invocation = script.prepare_invoke();
    invocation
        .key(&hold_key)
        .arg(now)
        .arg(token)
        .arg(caller_phone)
        .arg(caller_id)
        .arg(order_id.to_string());
    let result: Vec<String> = invocation
        .invoke_async(conn)
        .await
        .context("invoke claim.lua")?;
    match result.first().map(String::as_str) {
        Some("ok") => {
            let event_id = Uuid::parse_str(result.get(1).context("missing event_id")?)?;
            let phone = result.get(2).cloned().unwrap_or_default();
            let id_hash = result.get(3).cloned().unwrap_or_default();
            let expires_at = result
                .get(4)
                .context("missing expires_at")?
                .parse::<i64>()?;
            let items: Vec<StoredHoldItem> =
                serde_json::from_str(result.get(5).context("missing items")?)?;
            Ok(ClaimOutcome::Claimed(StoredHold {
                event_id,
                phone,
                id_hash,
                expires_at,
                items,
            }))
        }
        Some("not_found") => Ok(ClaimOutcome::NotFound),
        Some("expired") => Ok(ClaimOutcome::Expired),
        Some("already_claimed") => Ok(ClaimOutcome::AlreadyClaimed),
        Some("owner_mismatch") => Ok(ClaimOutcome::OwnerMismatch),
        other => anyhow::bail!("unexpected claim.lua result: {other:?}"),
    }
}

pub async fn unclaim_hold(
    conn: &mut ConnectionManager,
    token: &str,
    order_id: Uuid,
) -> Result<bool> {
    let hold_key = format!("{HOLD_PREFIX}{token}");
    let script = redis::Script::new(UNCLAIM_LUA);
    let mut invocation = script.prepare_invoke();
    invocation.key(&hold_key).arg(order_id.to_string());
    let result: Vec<String> = invocation
        .invoke_async(conn)
        .await
        .context("invoke unclaim.lua")?;
    Ok(result.first().map(String::as_str) == Some("1"))
}

pub fn shared(conn: ConnectionManager) -> Arc<tokio::sync::Mutex<ConnectionManager>> {
    Arc::new(tokio::sync::Mutex::new(conn))
}
