#![allow(dead_code)]

use std::sync::{Arc, OnceLock};

use chrono::{Duration, Utc};
use jsonwebtoken::{encode, Algorithm, EncodingKey, Header};
use metrics_exporter_prometheus::PrometheusHandle;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use sqlx::postgres::PgPoolOptions;
use tokio::sync::{Mutex, OwnedMutexGuard};
use uuid::Uuid;

use booking::adapters::{broker, postgres, redis_holds};
use booking::app::checkout::{self, CheckoutInput, CheckoutOutcome, GuestDetails};
use booking::app::place_hold::{self, PlaceHoldInput, PlaceHoldResult};
use booking::config::Config;
use booking::domain::hold::HoldItemRequest;
use booking::error::CodedError;
use booking::state::AppState;
use booking::telemetry;
use booking::transport::auth::AuthContext;
use booking::transport::http;

pub const ADMIN_URL: &str = "postgres://postgres:postgres@localhost:5432/nafapass";
pub const BOOKING_URL: &str = "postgres://booking_user:booking_user_pw@localhost:5432/nafapass";
pub const REDIS_URL: &str = "redis://127.0.0.1:6379/15";
pub const RABBIT_URL: &str = "amqp://guest:guest@localhost:5672/%2f";
pub const TEST_SECRET: &str = "test-secret";

static TEST_LOCK: OnceLock<Arc<Mutex<()>>> = OnceLock::new();
static METRICS: OnceLock<PrometheusHandle> = OnceLock::new();

fn test_lock() -> Arc<Mutex<()>> {
    TEST_LOCK.get_or_init(|| Arc::new(Mutex::new(()))).clone()
}

fn metrics_handle() -> PrometheusHandle {
    METRICS
        .get_or_init(|| telemetry::install_metrics().expect("install metrics once"))
        .clone()
}

pub struct TestOptions {
    pub auth_disabled: bool,
    pub hold_ttl_seconds: i64,
    pub max_tickets_per_hold: i32,
}

impl Default for TestOptions {
    fn default() -> Self {
        Self {
            auth_disabled: true,
            hold_ttl_seconds: 600,
            max_tickets_per_hold: 10,
        }
    }
}

pub struct TestContext {
    pub state: AppState,
    pub exchange: String,
    pub queue: String,
    pub dlq_queue: String,
    _guard: OwnedMutexGuard<()>,
}

impl TestContext {
    pub async fn new() -> Self {
        Self::with_options(TestOptions::default()).await
    }

    pub async fn with_options(options: TestOptions) -> Self {
        let guard = test_lock().lock_owned().await;
        let admin = PgPoolOptions::new()
            .max_connections(2)
            .connect(ADMIN_URL)
            .await
            .expect("connect admin postgres");
        prepare_schema(&admin).await;
        drop(admin);

        let pool = postgres::connect(BOOKING_URL, 30)
            .await
            .expect("connect booking postgres");
        postgres::migrate(&pool).await.expect("run migrations");
        sqlx::query(
            "TRUNCATE orders, order_items, inventory, booking_events, outbox, inbox, \
             inbox_offsets, idempotency_keys RESTART IDENTITY CASCADE",
        )
        .execute(&pool)
        .await
        .expect("truncate booking tables");

        let mut redis = redis_holds::connect(REDIS_URL)
            .await
            .expect("connect redis");
        let _: String = redis::cmd("FLUSHDB")
            .query_async(&mut redis)
            .await
            .expect("flush redis test db");

        let exchange = format!("booking.test.exchange.{}", Uuid::new_v4().simple());
        let queue = format!("booking.test.queue.{}", Uuid::new_v4().simple());
        let dlq_exchange = format!("booking.test.dlq.exchange.{}", Uuid::new_v4().simple());
        let dlq_queue = format!("booking.test.dlq.queue.{}", Uuid::new_v4().simple());
        let dlq_routing_key = format!("booking.test.dlq.{}", Uuid::new_v4().simple());
        let rabbit = broker::connect(
            RABBIT_URL,
            &broker::Topology {
                exchange: exchange.clone(),
                queue: queue.clone(),
                dlq_exchange: dlq_exchange.clone(),
                dlq_queue: dlq_queue.clone(),
                dlq_routing_key: dlq_routing_key.clone(),
            },
        )
        .await
        .expect("connect rabbitmq");

        let config = Config {
            http_addr: "127.0.0.1:0".parse().unwrap(),
            database_url: BOOKING_URL.to_string(),
            redis_url: REDIS_URL.to_string(),
            rabbitmq_url: RABBIT_URL.to_string(),
            rabbitmq_exchange: exchange.clone(),
            rabbitmq_queue: queue.clone(),
            rabbitmq_consumer_tag: format!("test-{}", Uuid::new_v4().simple()),
            rabbitmq_dlq_exchange: dlq_exchange,
            rabbitmq_dlq_queue: dlq_queue.clone(),
            rabbitmq_dlq_routing_key: dlq_routing_key,
            rabbitmq_max_attempts: 5,
            hold_ttl_seconds: options.hold_ttl_seconds,
            max_tickets_per_hold: options.max_tickets_per_hold,
            idempotency_ttl_hours: 24,
            outbox_poll_ms: 50,
            expiry_poll_ms: 100,
            holder_id_key: [0x11; 32],
            auth_disabled: options.auth_disabled,
            auth_jwks_url: None,
            auth_jwt_hmac_secret: if options.auth_disabled {
                None
            } else {
                Some(TEST_SECRET.to_string())
            },
            auth_issuer: None,
        };
        let state = AppState::new(pool, redis, rabbit, config, metrics_handle());
        Self {
            state,
            exchange,
            queue,
            dlq_queue,
            _guard: guard,
        }
    }

    pub async fn spawn_http(&self) -> String {
        let app = http::router(self.state.clone());
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
            .await
            .expect("bind test port");
        let addr = listener.local_addr().expect("local addr");
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });
        format!("http://{addr}")
    }

    pub async fn seed_event(&self, event_id: Uuid, status: &str, is_free: bool, version: i64) {
        sqlx::query(
            "INSERT INTO booking_events \
             (event_id, name, starts_at, ends_at, is_free, status, version) \
             VALUES ($1, 'Test Event', now(), now() + interval '1 day', $2, $3, $4)",
        )
        .bind(event_id)
        .bind(is_free)
        .bind(status)
        .bind(version)
        .execute(&self.state.pool)
        .await
        .expect("seed event");
    }

    pub async fn seed_inventory(
        &self,
        ticket_type_id: Uuid,
        event_id: Uuid,
        capacity: i32,
        sold: i32,
        price_cents: i64,
        on_sale: bool,
    ) {
        sqlx::query(
            "INSERT INTO inventory \
             (ticket_type_id, event_id, capacity, sold, price_cents, currency_code, on_sale) \
             VALUES ($1, $2, $3, $4, $5, 'KES', $6)",
        )
        .bind(ticket_type_id)
        .bind(event_id)
        .bind(capacity)
        .bind(sold)
        .bind(price_cents)
        .bind(on_sale)
        .execute(&self.state.pool)
        .await
        .expect("seed inventory");
    }
}

async fn prepare_schema(admin: &sqlx::PgPool) {
    sqlx::query("CREATE SCHEMA IF NOT EXISTS booking")
        .execute(admin)
        .await
        .expect("create booking schema");
    let exists: bool =
        sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname = 'booking_user')")
            .fetch_one(admin)
            .await
            .expect("check booking_user");
    if !exists {
        sqlx::query("CREATE ROLE booking_user LOGIN PASSWORD 'booking_user_pw'")
            .execute(admin)
            .await
            .expect("create booking_user");
    }
    for statement in [
        "GRANT USAGE, CREATE ON SCHEMA booking TO booking_user",
        "GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA booking TO booking_user",
        "ALTER DEFAULT PRIVILEGES IN SCHEMA booking GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO booking_user",
        "ALTER DEFAULT PRIVILEGES IN SCHEMA booking GRANT USAGE, SELECT ON SEQUENCES TO booking_user",
        "ALTER SCHEMA booking OWNER TO booking_user",
    ] {
        sqlx::query(statement)
            .execute(admin)
            .await
            .expect("grant booking privileges");
    }
}

pub fn user_auth(phone: &str, id_number: &str) -> AuthContext {
    AuthContext {
        subject: format!("user-{phone}"),
        phone: if phone.is_empty() {
            None
        } else {
            Some(phone.to_string())
        },
        national_id: if id_number.is_empty() {
            None
        } else {
            Some(id_number.to_string())
        },
        kind: booking::transport::auth::TokenKind::Guest,
        anonymous: false,
    }
}

pub fn anonymous_auth() -> AuthContext {
    AuthContext::anonymous()
}

pub async fn place_hold_direct(
    ctx: &TestContext,
    event_id: Uuid,
    items: Vec<(Uuid, i32)>,
    auth: &AuthContext,
) -> Result<PlaceHoldResult, CodedError> {
    place_hold::place_hold(
        &ctx.state,
        auth,
        PlaceHoldInput {
            event_id,
            items: items
                .into_iter()
                .map(|(ticket_type_id, quantity)| HoldItemRequest {
                    ticket_type_id,
                    quantity,
                })
                .collect(),
        },
    )
    .await
}

pub async fn checkout_direct(
    ctx: &TestContext,
    hold_token: &str,
    key: &str,
    auth: &AuthContext,
    guest: Option<GuestDetails>,
) -> Result<CheckoutOutcome, CodedError> {
    let request_hash = Sha256::digest(format!("{hold_token}:{key}").as_bytes()).to_vec();
    checkout::checkout(
        &ctx.state,
        CheckoutInput {
            hold_token: hold_token.to_string(),
            guest,
            idempotency_key: key.to_string(),
            request_hash,
            request_id: Some(Uuid::new_v4()),
            caller_phone: auth.phone().to_string(),
            caller_id: auth.id_number().to_string(),
            buyer_user_id: None,
        },
    )
    .await
}

pub fn jwt_token(claims: Value) -> String {
    let mut claims = claims;
    let exp = Utc::now() + Duration::hours(1);
    claims["exp"] = json!(exp.timestamp() as usize);
    encode(
        &Header::new(Algorithm::HS256),
        &claims,
        &EncodingKey::from_secret(TEST_SECRET.as_bytes()),
    )
    .expect("encode test jwt")
}

pub fn jwt_token_expired(claims: Value) -> String {
    let mut claims = claims;
    let exp = Utc::now() - Duration::hours(1);
    claims["exp"] = json!(exp.timestamp() as usize);
    encode(
        &Header::new(Algorithm::HS256),
        &claims,
        &EncodingKey::from_secret(TEST_SECRET.as_bytes()),
    )
    .expect("encode expired test jwt")
}

pub async fn redis_conn(ctx: &TestContext) -> redis::aio::ConnectionManager {
    let _ = ctx;
    redis_holds::connect(REDIS_URL)
        .await
        .expect("connect redis for assertion")
}

pub async fn held_count(ctx: &TestContext, ticket_type_id: Uuid) -> i32 {
    let mut redis = redis_conn(ctx).await;
    redis_holds::held_count(&mut redis, ticket_type_id)
        .await
        .expect("read held count")
}

pub async fn count_rows(ctx: &TestContext, table: &str, where_clause: &str) -> i64 {
    let sql = format!("SELECT COUNT(*)::bigint FROM {table} WHERE {where_clause}");
    sqlx::query_scalar(&sql)
        .fetch_one(&ctx.state.pool)
        .await
        .expect("count rows")
}
