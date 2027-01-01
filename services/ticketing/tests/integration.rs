mod common;

use axum::http::Method;
use chrono::{Duration, Utc};
use lapin::options::{BasicGetOptions, BasicPublishOptions};
use lapin::types::{AMQPValue, FieldTable};
use lapin::BasicProperties;
use serde_json::{json, Value};
use uuid::Uuid;

use common::{TestContext, TestOptions, TEST_LINK_SECRET};
use ticketing::app::check_in::{self, CheckInInput};
use ticketing::app::issue_tickets::{self, IssueOutcome, OrderItem, OrderPaidData};
use ticketing::app::render_document::sign_ticket_token;
use ticketing::domain::message::EventEnvelope;

fn request_hash(tag: &str) -> Vec<u8> {
    let mut hasher = sha2::Sha256::new();
    use sha2::Digest;
    hasher.update(tag.as_bytes());
    hasher.finalize().to_vec()
}

fn check_input(code: &str, event_id: Uuid, key: &str, staff_id: Uuid) -> CheckInInput {
    CheckInInput {
        code: code.to_string(),
        event_id,
        idempotency_key: key.to_string(),
        request_hash: request_hash(key),
        staff_id,
        client_ip: "10.0.0.1".to_string(),
    }
}

#[tokio::test]
async fn order_paid_twice_issues_same_tickets_as_once() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let order_id = Uuid::new_v4();
    let ticket_type_id = Uuid::new_v4();

    let first = ctx
        .issue_order(order_id, event_id, &[(ticket_type_id, 2)])
        .await;
    assert_eq!(first, IssueOutcome::Issued(2));
    let count: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM tickets WHERE order_id = $1")
        .bind(order_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(count, 2);

    let second = ctx
        .issue_order(order_id, event_id, &[(ticket_type_id, 2)])
        .await;
    assert_eq!(second, IssueOutcome::Issued(0));
    let count_after: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM tickets WHERE order_id = $1")
        .bind(order_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(count_after, 2);

    let another_order = Uuid::new_v4();
    let message_id = Uuid::new_v4();
    let data = OrderPaidData {
        order_id: another_order,
        event_id,
        buyer_user_id: None,
        items: vec![OrderItem {
            ticket_type_id,
            quantity: 1,
        }],
        recipient: None,
    };
    let a = issue_tickets::handle_order_paid(&ctx.state, message_id, None, data.clone())
        .await
        .unwrap();
    let b = issue_tickets::handle_order_paid(&ctx.state, message_id, None, data)
        .await
        .unwrap();
    assert_eq!(a, IssueOutcome::Issued(1));
    assert_eq!(b, IssueOutcome::Duplicate);

    let payload: Value = sqlx::query_scalar(
        "SELECT payload FROM outbox WHERE routing_key = 'tickets.issued' ORDER BY id ASC LIMIT 1",
    )
    .fetch_one(&ctx.state.pool)
    .await
    .unwrap();
    assert_eq!(payload["event_type"], "tickets.issued");
    let tickets = payload["data"]["tickets"].as_array().unwrap();
    assert_eq!(tickets.len(), 2);
    for ticket in tickets {
        let code = ticket["code"].as_str().unwrap();
        assert_eq!(code.len(), 12);
        assert!(ticket["ticket_id"].is_string());
        assert!(ticket["ticket_type_id"].is_string());
    }
}

#[tokio::test]
async fn cancellation_before_order_paid_issues_nothing_valid() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    ctx.handle_event(EventEnvelope::new(
        "event.cancelled",
        event_id.to_string(),
        Some(1),
        None,
        json!({"event_id": event_id, "reason": "venue closed"}),
    ))
    .await;
    let order_id = Uuid::new_v4();
    let outcome = ctx
        .issue_order(order_id, event_id, &[(Uuid::new_v4(), 2)])
        .await;
    assert_eq!(outcome, IssueOutcome::SkippedCancelled);
    let count: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM tickets WHERE order_id = $1")
        .bind(order_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(count, 0);
    let status: String = sqlx::query_scalar("SELECT status FROM orders WHERE order_id = $1")
        .bind(order_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(status, "cancelled");
}

#[tokio::test]
async fn code_collision_triggers_regeneration() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    ctx.seed_valid_ticket(event_id, "AAAAAAAAAAAA").await;
    let order_id = Uuid::new_v4();
    let data = OrderPaidData {
        order_id,
        event_id,
        buyer_user_id: None,
        items: vec![OrderItem {
            ticket_type_id: Uuid::new_v4(),
            quantity: 1,
        }],
        recipient: None,
    };
    let mut codes = vec!["AAAAAAAAAAAA".to_string(), "BBBBBBBBBBBB".to_string()].into_iter();
    let outcome = issue_tickets::handle_order_paid_with_generator(
        &ctx.state,
        Uuid::new_v4(),
        None,
        data,
        || codes.next().unwrap_or_else(|| "CCCCCCCCCCCC".to_string()),
    )
    .await
    .unwrap();
    assert_eq!(outcome, IssueOutcome::Issued(1));
    let code: String = sqlx::query_scalar("SELECT code FROM tickets WHERE order_id = $1")
        .bind(order_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(code, "BBBBBBBBBBBB");
}

#[tokio::test]
async fn twenty_gates_scan_one_code_atomically() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let staff_id = Uuid::new_v4();
    ctx.insert_event(event_id, "Event", "Hall", Utc::now() + Duration::hours(1))
        .await;
    ctx.assign_staff(event_id, staff_id).await;
    ctx.seed_valid_ticket(event_id, "ABCDEFGHJKLM").await;

    let mut handles = Vec::new();
    for index in 0..20 {
        let state = ctx.state.clone();
        let input = check_input("ABCDEFGHJKLM", event_id, &format!("gate-{index}"), staff_id);
        handles.push(tokio::spawn(async move {
            check_in::check_in(&state, input).await
        }));
    }
    let mut admitted = 0;
    let mut already_used = 0;
    for handle in handles {
        let response = handle.await.unwrap().expect("check-in result");
        match response.status.as_str() {
            "admitted" => admitted += 1,
            "already_used" => already_used += 1,
            other => panic!("unexpected status {other}"),
        }
    }
    assert_eq!(admitted, 1);
    assert_eq!(already_used, 19);
    let used_at: Option<chrono::DateTime<Utc>> =
        sqlx::query_scalar("SELECT used_at FROM tickets WHERE code = 'ABCDEFGHJKLM'")
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    assert!(used_at.is_some());
    let scans: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM check_ins")
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(scans, 20);
}

#[tokio::test]
async fn retry_returns_original_result_and_normalises_input() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let staff_id = Uuid::new_v4();
    ctx.insert_event(event_id, "Event", "Hall", Utc::now() + Duration::hours(1))
        .await;
    ctx.assign_staff(event_id, staff_id).await;
    ctx.seed_valid_ticket(event_id, "ABCDEFGHJKLM").await;
    let token = ctx.token(staff_id);
    let path = "/api/v1/ticketing/check-in";
    let body = json!({"code": " abcd efgh jklm ", "event_id": event_id});

    let (status, first, _) = ctx
        .request(
            Method::POST,
            path,
            Some(&token),
            Some("scan-retry"),
            Some(body.clone()),
            Some("192.168.1.5"),
        )
        .await;
    assert_eq!(status.as_u16(), 200);
    assert_eq!(first["status"], "admitted");
    let first_time = first["scanned_at"].clone();

    let (status, second, _) = ctx
        .request(
            Method::POST,
            path,
            Some(&token),
            Some("scan-retry"),
            Some(body.clone()),
            Some("192.168.1.5"),
        )
        .await;
    assert_eq!(status.as_u16(), 200);
    assert_eq!(second["status"], "admitted");
    assert_eq!(second["scanned_at"], first_time);

    let (status, third, _) = ctx
        .request(
            Method::POST,
            path,
            Some(&token),
            Some("scan-second-person"),
            Some(body),
            Some("192.168.1.6"),
        )
        .await;
    assert_eq!(status.as_u16(), 200);
    assert_eq!(third["status"], "already_used");
    assert_eq!(third["scanned_at"], first_time);

    let scans: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM check_ins")
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(scans, 2);
}

#[tokio::test]
async fn unassigned_staff_cannot_check_in_or_view_dashboard() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let assigned_staff = Uuid::new_v4();
    let other_staff = Uuid::new_v4();
    ctx.insert_event(event_id, "Event", "Hall", Utc::now() + Duration::hours(1))
        .await;
    ctx.assign_staff(event_id, assigned_staff).await;
    ctx.seed_valid_ticket(event_id, "HHHHHHHHHHHH").await;
    let other_token = ctx.token(other_staff);
    let assigned_token = ctx.token(assigned_staff);
    let body = json!({"code": "HHHHHHHHHHHH", "event_id": event_id});

    let (status, _, _) = ctx
        .request(
            Method::POST,
            "/api/v1/ticketing/check-in",
            Some(&other_token),
            Some("denied-scan"),
            Some(body.clone()),
            None,
        )
        .await;
    assert_eq!(status.as_u16(), 403);

    let (status, _, _) = ctx
        .request(
            Method::POST,
            "/api/v1/ticketing/check-in",
            Some(&assigned_token),
            Some("allowed-scan"),
            Some(body),
            None,
        )
        .await;
    assert_eq!(status.as_u16(), 200);

    let dashboard = format!("/api/v1/ticketing/gates/dashboard?event_id={event_id}");
    let (status, _, _) = ctx
        .request(
            Method::GET,
            &dashboard,
            Some(&other_token),
            None,
            None,
            None,
        )
        .await;
    assert_eq!(status.as_u16(), 403);

    let (status, value, _) = ctx
        .request(
            Method::GET,
            &dashboard,
            Some(&assigned_token),
            None,
            None,
            None,
        )
        .await;
    assert_eq!(status.as_u16(), 200);
    assert_eq!(value["admitted_count"], 1);
    assert_eq!(value["denied_count"], 0);
}

#[tokio::test]
async fn void_unknown_other_event_and_rate_limit() {
    let ctx = TestContext::with_options(TestOptions {
        rate_limit_max: 3,
        rate_limit_window_secs: 60,
    })
    .await;
    let event_id = Uuid::new_v4();
    let other_event = Uuid::new_v4();
    let staff_id = Uuid::new_v4();
    ctx.insert_event(event_id, "Event", "Hall", Utc::now() + Duration::hours(1))
        .await;
    ctx.assign_staff(event_id, staff_id).await;
    ctx.insert_ticket(
        Uuid::new_v4(),
        event_id,
        Uuid::new_v4(),
        1,
        "CCCCCCCCCCCC",
        "void",
    )
    .await;
    ctx.insert_ticket(
        Uuid::new_v4(),
        other_event,
        Uuid::new_v4(),
        1,
        "DDDDDDDDDDDD",
        "valid",
    )
    .await;
    ctx.seed_valid_ticket(event_id, "FFFFFFFFFFFF").await;

    let voided = check_in::check_in(
        &ctx.state,
        check_input("CCCCCCCCCCCC", event_id, "wrong-1", staff_id),
    )
    .await
    .unwrap();
    assert_eq!(voided.status, "void");

    let unknown = check_in::check_in(
        &ctx.state,
        check_input("EEEEEEEEEEEE", event_id, "wrong-2", staff_id),
    )
    .await
    .unwrap();
    assert_eq!(unknown.status, "invalid");

    let other = check_in::check_in(
        &ctx.state,
        check_input("DDDDDDDDDDDD", event_id, "wrong-3", staff_id),
    )
    .await
    .unwrap();
    assert_eq!(other.status, "invalid");

    let limited = check_in::check_in(
        &ctx.state,
        check_input("FFFFFFFFFFFF", event_id, "after-limit", staff_id),
    )
    .await
    .unwrap_err();
    assert_eq!(limited.code, "ticketing.rate_limited");

    let recorded: i64 =
        sqlx::query_scalar("SELECT COUNT(*) FROM check_ins WHERE result IN ('invalid', 'void')")
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    assert_eq!(recorded, 3);
}

#[tokio::test]
async fn refund_after_entry_flags_admin_and_voids_unused() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let staff_id = Uuid::new_v4();
    let order_id = Uuid::new_v4();
    ctx.insert_event(event_id, "Event", "Hall", Utc::now() + Duration::hours(1))
        .await;
    ctx.assign_staff(event_id, staff_id).await;
    ctx.issue_order(order_id, event_id, &[(Uuid::new_v4(), 2)])
        .await;
    let codes: Vec<String> =
        sqlx::query_scalar("SELECT code FROM tickets WHERE order_id = $1 ORDER BY seat_no")
            .bind(order_id)
            .fetch_all(&ctx.state.pool)
            .await
            .unwrap();
    assert_eq!(codes.len(), 2);

    let admitted = check_in::check_in(
        &ctx.state,
        check_input(&codes[0], event_id, "entry-1", staff_id),
    )
    .await
    .unwrap();
    assert_eq!(admitted.status, "admitted");

    ctx.handle_event(EventEnvelope::new(
        "refund.completed",
        order_id.to_string(),
        Some(1),
        None,
        json!({
            "refund_id": Uuid::new_v4(),
            "order_id": order_id,
            "amount_cents": 0,
            "currency_code": "KES"
        }),
    ))
    .await;

    let used_flag: bool = sqlx::query_scalar(
        "SELECT flagged_for_admin FROM tickets WHERE order_id = $1 AND status = 'used'",
    )
    .bind(order_id)
    .fetch_one(&ctx.state.pool)
    .await
    .unwrap();
    assert!(used_flag);
    let void_status: String =
        sqlx::query_scalar("SELECT status FROM tickets WHERE order_id = $1 AND status = 'void'")
            .bind(order_id)
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    assert_eq!(void_status, "void");
}

#[tokio::test]
async fn ticket_rendering_auth_escaping_and_updates() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let staff_id = Uuid::new_v4();
    let unassigned = Uuid::new_v4();
    let starts_at = Utc::now() + Duration::days(2);
    let ticket_id = ctx.seed_valid_ticket(event_id, "GGGGGGGGGGGG").await;
    ctx.handle_event(ctx.published_envelope(
        event_id,
        "<b>Show</b>",
        "Hall A",
        starts_at,
        &[staff_id],
        1,
    ))
    .await;

    let path = format!("/api/v1/ticketing/tickets/{ticket_id}");
    let (status, _, _) = ctx
        .request(Method::GET, &path, None, None, None, None)
        .await;
    assert_eq!(status.as_u16(), 401);

    let wrong = format!("{path}?token=deadbeef");
    let (status, _, _) = ctx
        .request(Method::GET, &wrong, None, None, None, None)
        .await;
    assert_eq!(status.as_u16(), 403);

    let token = sign_ticket_token(ticket_id, TEST_LINK_SECRET);
    let buyer_path = format!("{path}?token={token}");
    let (status, _, html) = ctx
        .request(Method::GET, &buyer_path, None, None, None, None)
        .await;
    assert_eq!(status.as_u16(), 200);
    assert!(html.contains("&lt;b&gt;Show&lt;/b&gt;"));
    assert!(!html.contains("<b>Show</b>"));
    assert!(html.contains("Hall A"));
    assert!(html.contains("<svg"));

    let unassigned_http = ctx.token(unassigned);
    let (status, _, _) = ctx
        .request(Method::GET, &path, Some(&unassigned_http), None, None, None)
        .await;
    assert_eq!(status.as_u16(), 403);

    let staff_token = ctx.token(staff_id);
    let (status, _, _) = ctx
        .request(Method::GET, &path, Some(&staff_token), None, None, None)
        .await;
    assert_eq!(status.as_u16(), 200);

    let moved = starts_at + Duration::days(1);
    ctx.handle_event(ctx.updated_envelope(
        event_id,
        "<b>Show</b>",
        "Hall B",
        moved,
        &[staff_id],
        2,
    ))
    .await;
    let (status, _, updated_html) = ctx
        .request(Method::GET, &buyer_path, None, None, None, None)
        .await;
    assert_eq!(status.as_u16(), 200);
    assert!(updated_html.contains("Hall B"));
    assert!(!updated_html.contains("Hall A"));
    assert!(updated_html.contains(&moved.to_rfc3339_opts(chrono::SecondsFormat::Secs, true)));
}

#[tokio::test]
async fn malformed_message_is_dead_lettered() {
    let ctx = TestContext::new().await;
    let consumer = tokio::spawn(ticketing::adapters::broker::run_consumer(ctx.state.clone()));
    let payload = b"{not-json".to_vec();

    publish_raw(&ctx, &payload).await;
    let (body, headers) = wait_for_dlq(&ctx).await;

    assert_eq!(body, payload);
    assert_eq!(header_u32(&headers, "x-attempts"), 1);
    assert_eq!(header_string(&headers, "x-error"), "malformed_envelope");
    consumer.abort();
}

#[tokio::test]
async fn permanent_handler_failure_is_dead_lettered_after_max_attempts() {
    let ctx = TestContext::new().await;
    let consumer = tokio::spawn(ticketing::adapters::broker::run_consumer(ctx.state.clone()));
    let envelope = EventEnvelope::new(
        "order.paid",
        Uuid::new_v4().to_string(),
        None,
        None,
        json!({}),
    );
    let payload = serde_json::to_vec(&envelope).unwrap();

    publish_raw(&ctx, &payload).await;
    let (body, headers) = wait_for_dlq(&ctx).await;

    assert_eq!(body, payload);
    assert_eq!(header_u32(&headers, "x-attempts"), 5);
    assert!(!header_string(&headers, "x-error").is_empty());
    consumer.abort();
}

async fn publish_raw(ctx: &TestContext, payload: &[u8]) {
    let channel = ctx.state.rabbit.create_channel().await.unwrap();
    channel
        .basic_publish(
            "",
            &ctx.queue,
            BasicPublishOptions::default(),
            payload,
            BasicProperties::default().with_delivery_mode(2),
        )
        .await
        .unwrap()
        .await
        .unwrap();
}

async fn wait_for_dlq(ctx: &TestContext) -> (Vec<u8>, FieldTable) {
    let channel = ctx.state.rabbit.create_channel().await.unwrap();
    for _ in 0..150 {
        if let Some(message) = channel
            .basic_get(&ctx.dlq_queue, BasicGetOptions::default())
            .await
            .unwrap()
        {
            let headers = message
                .delivery
                .properties
                .headers()
                .clone()
                .unwrap_or_default();
            return (message.delivery.data, headers);
        }
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    panic!("DLQ message was not delivered");
}

fn header_u32(headers: &FieldTable, key: &str) -> u32 {
    match headers.inner().get(key) {
        Some(AMQPValue::LongUInt(value)) => *value,
        Some(AMQPValue::LongInt(value)) => *value as u32,
        other => panic!("unexpected {key} header: {other:?}"),
    }
}

fn header_string(headers: &FieldTable, key: &str) -> String {
    match headers.inner().get(key) {
        Some(AMQPValue::LongString(value)) => value.to_string(),
        Some(AMQPValue::ShortString(value)) => value.to_string(),
        other => panic!("unexpected {key} header: {other:?}"),
    }
}
