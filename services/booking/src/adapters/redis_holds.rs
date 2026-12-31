use anyhow::{Context, Result};
use redis::aio::ConnectionManager;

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
