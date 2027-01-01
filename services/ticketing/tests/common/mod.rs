#![allow(dead_code)]

use std::sync::{Arc, OnceLock};

use axum::body::{to_bytes, Body};
use axum::http::{Method, Request, StatusCode};
use axum::Router;
use chrono::{DateTime, Duration, Utc};
use jsonwebtoken::{encode, Algorithm, EncodingKey, Header};
use metrics_exporter_prometheus::PrometheusHandle;
use serde_json::{json, Value};
use tokio::sync::{Mutex, OwnedMutexGuard};
use tower::ServiceExt;
use uuid::Uuid;

use ticketing::adapters::{broker, postgres};
use ticketing::app::issue_tickets::{self, IssueOutcome, OrderItem, OrderPaidData};
use ticketing::config::Config;
use ticketing::domain::message::EventEnvelope;
use ticketing::state::AppState;
use ticketing::telemetry;
use ticketing::transport::http;

pub const TICKETING_URL: &str =
    "postgres://ticketing_user:ticketing_user_pw@localhost:5432/nafapass";
pub const RABBIT_URL: &str = "amqp://guest:guest@localhost:5672/%2f";
pub const TEST_SECRET: &str = "ticketing-test-secret";
pub const TEST_LINK_SECRET: &str = "ticketing-link-secret";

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
    pub rate_limit_max: u64,
    pub rate_limit_window_secs: i64,
}

impl Default for TestOptions {
    fn default() -> Self {
        Self {
            rate_limit_max: 10,
            rate_limit_window_secs: 60,
        }
    }
}

pub struct TestContext {
    pub state: AppState,
    pub router: Router,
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
        let pool = postgres::connect(TICKETING_URL, 30)
            .await
            .expect("connect ticketing postgres");
        postgres::migrate(&pool).await.expect("run migrations");
        sqlx::query(
            "TRUNCATE event_staff, tickets, check_ins, order_items, orders, events, \
             cancelled_events, cancelled_orders, outbox, inbox RESTART IDENTITY CASCADE",
        )
        .execute(&pool)
        .await
        .expect("truncate ticketing tables");

        let exchange = format!("ticketing.test.exchange.{}", Uuid::new_v4().simple());
        let queue = format!("ticketing.test.queue.{}", Uuid::new_v4().simple());
        let dlq_exchange = format!("ticketing.test.dlq.exchange.{}", Uuid::new_v4().simple());
        let dlq_queue = format!("ticketing.test.dlq.queue.{}", Uuid::new_v4().simple());
        let dlq_routing_key = format!("ticketing.test.dlq.{}", Uuid::new_v4().simple());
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
            database_url: TICKETING_URL.to_string(),
            rabbitmq_url: RABBIT_URL.to_string(),
            rabbitmq_exchange: exchange.clone(),
            rabbitmq_queue: queue.clone(),
            rabbitmq_consumer_tag: format!("test-{}", Uuid::new_v4().simple()),
            rabbitmq_dlq_exchange: dlq_exchange,
            rabbitmq_dlq_queue: dlq_queue.clone(),
            rabbitmq_dlq_routing_key: dlq_routing_key,
            rabbitmq_max_attempts: 5,
            outbox_poll_ms: 50,
            auth_disabled: false,
            auth_jwks_url: None,
            auth_jwt_hmac_secret: Some(TEST_SECRET.to_string()),
            auth_issuer: None,
            ticket_hmac_secret: Some(TEST_LINK_SECRET.to_string()),
            checkin_rate_limit_max: options.rate_limit_max,
            checkin_rate_limit_window_secs: options.rate_limit_window_secs,
        };
        let state = AppState::new(pool, rabbit, config, metrics_handle());
        let router = http::router(state.clone());
        Self {
            state,
            router,
            exchange,
            queue,
            dlq_queue,
            _guard: guard,
        }
    }

    pub async fn truncate(&self) {
        sqlx::query(
            "TRUNCATE event_staff, tickets, check_ins, order_items, orders, events, \
             cancelled_events, cancelled_orders, outbox, inbox RESTART IDENTITY CASCADE",
        )
        .execute(&self.state.pool)
        .await
        .expect("truncate ticketing tables");
    }

    pub fn token(&self, staff_id: Uuid) -> String {
        #[derive(serde::Serialize)]
        struct Claims {
            sub: String,
            exp: usize,
            kind: &'static str,
        }
        let claims = Claims {
            sub: staff_id.to_string(),
            exp: (Utc::now() + Duration::hours(1)).timestamp() as usize,
            kind: "session",
        };
        encode(
            &Header::new(Algorithm::HS256),
            &claims,
            &EncodingKey::from_secret(TEST_SECRET.as_bytes()),
        )
        .expect("sign token")
    }

    pub async fn request(
        &self,
        method: Method,
        path: &str,
        token: Option<&str>,
        idempotency_key: Option<&str>,
        body: Option<Value>,
        client_ip: Option<&str>,
    ) -> (StatusCode, Value, String) {
        let mut builder = Request::builder().method(method).uri(path);
        if let Some(token) = token {
            builder = builder.header("authorization", format!("Bearer {token}"));
        }
        if let Some(key) = idempotency_key {
            builder = builder.header("idempotency-key", key);
        }
        if let Some(ip) = client_ip {
            builder = builder.header("x-forwarded-for", ip);
        }
        let request = if let Some(value) = body {
            builder
                .header("content-type", "application/json")
                .body(Body::from(value.to_string()))
                .unwrap()
        } else {
            builder.body(Body::empty()).unwrap()
        };
        let response = self.router.clone().oneshot(request).await.expect("request");
        let status = response.status();
        let bytes = to_bytes(response.into_body(), 4 * 1024 * 1024)
            .await
            .expect("read body");
        let text = String::from_utf8_lossy(&bytes).to_string();
        let value = serde_json::from_slice(&bytes).unwrap_or_else(|_| Value::Null);
        (status, value, text)
    }

    pub async fn insert_event(
        &self,
        event_id: Uuid,
        name: &str,
        venue_name: &str,
        starts_at: DateTime<Utc>,
    ) {
        sqlx::query(
            "INSERT INTO events (event_id, name, venue_name, starts_at, ends_at, status) \
             VALUES ($1, $2, $3, $4, $5, 'published')",
        )
        .bind(event_id)
        .bind(name)
        .bind(venue_name)
        .bind(starts_at)
        .bind(starts_at + Duration::hours(2))
        .execute(&self.state.pool)
        .await
        .expect("insert event");
    }

    pub async fn assign_staff(&self, event_id: Uuid, staff_id: Uuid) {
        sqlx::query(
            "INSERT INTO event_staff (event_id, user_id) VALUES ($1, $2) \
             ON CONFLICT (event_id, user_id) DO NOTHING",
        )
        .bind(event_id)
        .bind(staff_id)
        .execute(&self.state.pool)
        .await
        .expect("assign staff");
    }

    pub async fn insert_ticket(
        &self,
        order_id: Uuid,
        event_id: Uuid,
        ticket_type_id: Uuid,
        seat_no: i32,
        code: &str,
        status: &str,
    ) -> Uuid {
        let ticket_id = Uuid::new_v4();
        let used_at: Option<DateTime<Utc>> = if status == "used" {
            Some(Utc::now())
        } else {
            None
        };
        sqlx::query(
            "INSERT INTO tickets \
             (ticket_id, order_id, event_id, ticket_type_id, seat_no, code, status, used_at) \
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8)",
        )
        .bind(ticket_id)
        .bind(order_id)
        .bind(event_id)
        .bind(ticket_type_id)
        .bind(seat_no)
        .bind(code)
        .bind(status)
        .bind(used_at)
        .execute(&self.state.pool)
        .await
        .expect("insert ticket");
        ticket_id
    }

    pub async fn seed_valid_ticket(&self, event_id: Uuid, code: &str) -> Uuid {
        self.insert_ticket(Uuid::new_v4(), event_id, Uuid::new_v4(), 1, code, "valid")
            .await
    }

    pub async fn issue_order(
        &self,
        order_id: Uuid,
        event_id: Uuid,
        items: &[(Uuid, i32)],
    ) -> IssueOutcome {
        let data = OrderPaidData {
            order_id,
            event_id,
            buyer_user_id: None,
            items: items
                .iter()
                .map(|(ticket_type_id, quantity)| OrderItem {
                    ticket_type_id: *ticket_type_id,
                    quantity: *quantity,
                })
                .collect(),
            recipient: None,
        };
        issue_tickets::handle_order_paid(&self.state, Uuid::new_v4(), None, data)
            .await
            .expect("issue order")
    }

    pub async fn handle_event(&self, envelope: EventEnvelope) {
        broker::handle_envelope(&self.state, &envelope)
            .await
            .expect("handle event");
    }

    pub fn published_envelope(
        &self,
        event_id: Uuid,
        name: &str,
        venue_name: &str,
        starts_at: DateTime<Utc>,
        staff_ids: &[Uuid],
        version: i64,
    ) -> EventEnvelope {
        EventEnvelope::new(
            "event.published",
            event_id.to_string(),
            Some(version),
            None,
            json!({
                "event_id": event_id,
                "org_id": Uuid::new_v4(),
                "name": name,
                "venue_name": venue_name,
                "starts_at": starts_at,
                "ends_at": starts_at + Duration::hours(2),
                "is_free": true,
                "ticket_types": [],
                "staff_user_ids": staff_ids,
            }),
        )
    }

    pub fn updated_envelope(
        &self,
        event_id: Uuid,
        name: &str,
        venue_name: &str,
        starts_at: DateTime<Utc>,
        staff_ids: &[Uuid],
        version: i64,
    ) -> EventEnvelope {
        EventEnvelope::new(
            "event.updated",
            event_id.to_string(),
            Some(version),
            None,
            json!({
                "event_id": event_id,
                "name": name,
                "venue_name": venue_name,
                "starts_at": starts_at,
                "ends_at": starts_at + Duration::hours(2),
                "ticket_types": [],
                "staff_user_ids": staff_ids,
            }),
        )
    }
}
