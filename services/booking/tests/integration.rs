mod common;

use booking::adapters::{broker, redis_holds};
use booking::app::checkout::CheckoutOutcome;
use booking::app::confirm_payment::{self, ConfirmOutcome};
use booking::app::expire_orders;
use booking::domain::holder_id::HolderIdCrypto;
use booking::domain::message::EventEnvelope;
use booking::transport::rpc::{self, CapacityCheckRequest};
use common::*;
use lapin::options::{BasicGetOptions, BasicPublishOptions, QueueBindOptions, QueueDeclareOptions};
use lapin::types::{AMQPValue, FieldTable};
use lapin::BasicProperties;
use serde_json::{json, Value};
use uuid::Uuid;

async fn seed_standard(ctx: &TestContext, capacity: i32, price: i64) -> (Uuid, Uuid) {
    let event_id = Uuid::new_v4();
    let ticket_type_id = Uuid::new_v4();
    ctx.seed_event(event_id, "published", false, 1).await;
    ctx.seed_inventory(ticket_type_id, event_id, capacity, 0, price, true)
        .await;
    (event_id, ticket_type_id)
}

#[tokio::test]
async fn health_ready_metrics_and_request_id() {
    let ctx = TestContext::new().await;
    let base = ctx.spawn_http().await;
    let client = reqwest::Client::new();
    let request_id = Uuid::new_v4().to_string();

    let live = client
        .get(format!("{base}/health/live"))
        .header("X-Request-Id", &request_id)
        .send()
        .await
        .unwrap();
    assert_eq!(live.status(), 200);
    assert_eq!(
        live.headers()
            .get("x-request-id")
            .unwrap()
            .to_str()
            .unwrap(),
        request_id
    );
    assert_eq!(live.json::<Value>().await.unwrap()["status"], "ok");

    let ready = client
        .get(format!("{base}/health/ready"))
        .send()
        .await
        .unwrap();
    assert_eq!(ready.status(), 200);
    assert_eq!(ready.json::<Value>().await.unwrap()["status"], "ok");

    let metrics = client.get(format!("{base}/metrics")).send().await.unwrap();
    assert_eq!(metrics.status(), 200);
    let body = metrics.text().await.unwrap();
    assert!(body.contains("http_requests_total"));
}

#[tokio::test]
async fn hold_release_once_and_expiry_frees_seats() {
    let ctx = TestContext::with_options(TestOptions {
        hold_ttl_seconds: 1,
        ..Default::default()
    })
    .await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 2, 1000).await;
    let auth = user_auth("0711000001", "ID-1");

    let first = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 2)], &auth)
        .await
        .unwrap();
    assert_eq!(held_count(&ctx, ticket_type_id).await, 2);
    let mut redis = redis_conn(&ctx).await;
    assert!(redis_holds::release_hold(&mut redis, &first.hold_token)
        .await
        .unwrap());
    assert!(!redis_holds::release_hold(&mut redis, &first.hold_token)
        .await
        .unwrap());
    assert_eq!(held_count(&ctx, ticket_type_id).await, 0);

    let second = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 2)], &auth)
        .await
        .unwrap();
    assert!(!second.hold_token.is_empty());
    tokio::time::sleep(std::time::Duration::from_millis(1200)).await;
    let released = redis_holds::purge_expired(&mut redis, chrono::Utc::now().timestamp())
        .await
        .unwrap();
    assert!(released >= 1);
    assert_eq!(held_count(&ctx, ticket_type_id).await, 0);

    place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 2)], &auth)
        .await
        .unwrap();
}

#[tokio::test]
async fn multi_type_hold_is_all_or_none() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let type_a = Uuid::new_v4();
    let type_b = Uuid::new_v4();
    ctx.seed_event(event_id, "published", false, 1).await;
    ctx.seed_inventory(type_a, event_id, 5, 0, 1000, true).await;
    ctx.seed_inventory(type_b, event_id, 1, 0, 2000, true).await;
    let auth = user_auth("0711000002", "ID-2");

    let error = place_hold_direct(&ctx, event_id, vec![(type_a, 1), (type_b, 2)], &auth)
        .await
        .unwrap_err();
    assert_eq!(error.status(), 409);
    assert_eq!(error.code, "booking.seat_unavailable");
    assert_eq!(held_count(&ctx, type_a).await, 0);
    assert_eq!(held_count(&ctx, type_b).await, 0);

    place_hold_direct(&ctx, event_id, vec![(type_a, 1), (type_b, 1)], &auth)
        .await
        .unwrap();
    assert_eq!(held_count(&ctx, type_a).await, 1);
    assert_eq!(held_count(&ctx, type_b).await, 1);
}

#[tokio::test]
async fn hold_validation_per_person_limits_and_passport() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 20, 1000).await;
    let other_event = Uuid::new_v4();
    ctx.seed_event(other_event, "published", false, 1).await;
    let auth = user_auth("0711000003", "ID-3");

    for items in [
        vec![],
        vec![(ticket_type_id, 0)],
        vec![(ticket_type_id, -1)],
        vec![(ticket_type_id, 11)],
        vec![(ticket_type_id, 1), (ticket_type_id, 1)],
    ] {
        let error = place_hold_direct(&ctx, event_id, items, &auth)
            .await
            .unwrap_err();
        assert_eq!(error.status(), 400);
        assert_eq!(error.code, "booking.invalid_quantity");
    }

    let wrong_event = place_hold_direct(&ctx, other_event, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap_err();
    assert_eq!(wrong_event.status(), 400);
    assert_eq!(wrong_event.code, "booking.ticket_type_mismatch");

    place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();

    let same_phone = place_hold_direct(
        &ctx,
        event_id,
        vec![(ticket_type_id, 1)],
        &user_auth("0711000003", "ID-OTHER"),
    )
    .await
    .unwrap_err();
    assert_eq!(same_phone.code, "booking.hold_limit_reached");

    let same_id = place_hold_direct(
        &ctx,
        event_id,
        vec![(ticket_type_id, 1)],
        &user_auth("0711000099", "ID-3"),
    )
    .await
    .unwrap_err();
    assert_eq!(same_id.code, "booking.hold_limit_reached");

    place_hold_direct(
        &ctx,
        event_id,
        vec![(ticket_type_id, 1)],
        &user_auth("0711000004", "PASSPORT-3"),
    )
    .await
    .unwrap();
}

#[tokio::test]
async fn redis_failure_refuses_holds_without_fallback() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 5, 1000).await;
    let auth = user_auth("0711000005", "ID-5");
    let mut redis = redis_conn(&ctx).await;
    let held_key = format!("booking:tt:{ticket_type_id}:held");
    redis::cmd("HSET")
        .arg(&held_key)
        .arg("not-an-integer")
        .arg("1")
        .query_async::<()>(&mut redis)
        .await
        .unwrap();

    let error = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap_err();
    assert_eq!(error.status(), 503);
    assert_eq!(error.code, "booking.holds_unavailable");

    redis::cmd("DEL")
        .arg(&held_key)
        .query_async::<()>(&mut redis)
        .await
        .unwrap();
    place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
}

#[tokio::test]
async fn holder_id_is_encrypted_and_hashed_not_plaintext() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 2, 1000).await;
    let auth = user_auth("0711000015", "SENSITIVE-ID-15");
    let hold = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    let outcome = checkout_direct(&ctx, &hold.hold_token, "key-encrypted-id", &auth, None)
        .await
        .unwrap();
    let CheckoutOutcome::Created(order) = outcome else {
        panic!("expected created order");
    };
    let (encrypted, hash): (Option<Vec<u8>>, Vec<u8>) =
        sqlx::query_as("SELECT holder_id_encrypted, holder_id_hash FROM orders WHERE id = $1")
            .bind(order.id)
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    let encrypted = encrypted.expect("holder id should be encrypted");
    assert!(!encrypted
        .windows(b"SENSITIVE-ID-15".len())
        .any(|window| window == b"SENSITIVE-ID-15"));
    let crypto = HolderIdCrypto::new(ctx.state.config.holder_id_key);
    assert_eq!(crypto.decrypt(&encrypted).unwrap(), "SENSITIVE-ID-15");
    assert_eq!(hash, crypto.hash("SENSITIVE-ID-15"));

    let old_column: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM information_schema.columns \
         WHERE table_schema = 'booking' AND table_name = 'orders' AND column_name = 'holder_id'",
    )
    .fetch_one(&ctx.state.pool)
    .await
    .unwrap();
    assert_eq!(old_column, 0);
}

#[tokio::test]
async fn price_change_after_hold_uses_captured_price() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 1, 5000).await;
    let auth = user_auth("0711000006", "ID-6");
    let hold = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();

    sqlx::query("UPDATE inventory SET price_cents = 9000 WHERE ticket_type_id = $1")
        .bind(ticket_type_id)
        .execute(&ctx.state.pool)
        .await
        .unwrap();

    let outcome = checkout_direct(&ctx, &hold.hold_token, "key-price", &auth, None)
        .await
        .unwrap();
    let CheckoutOutcome::Created(order) = outcome else {
        panic!("expected created order");
    };
    assert_eq!(order.total_cents, 5000);
    assert_eq!(order.items[0].unit_price_cents, 5000);
}

#[tokio::test]
async fn checkout_is_idempotent_and_order_status_is_readable() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 2, 1500).await;
    let base = ctx.spawn_http().await;
    let client = reqwest::Client::new();
    let payload = json!({
        "event_id": event_id,
        "items": [{ "ticket_type_id": ticket_type_id, "quantity": 1 }]
    });

    let hold_response = client
        .post(format!("{base}/api/v1/booking/holds"))
        .json(&payload)
        .send()
        .await
        .unwrap();
    assert_eq!(hold_response.status(), 201);
    let hold_body: Value = hold_response.json().await.unwrap();
    let hold_token = hold_body["hold_token"].as_str().unwrap().to_string();

    let checkout_body = json!({ "hold_token": hold_token });
    let first = client
        .post(format!("{base}/api/v1/booking/checkout"))
        .header("Idempotency-Key", "idem-1")
        .json(&checkout_body)
        .send()
        .await
        .unwrap();
    assert_eq!(first.status(), 201);
    let order: Value = first.json().await.unwrap();
    let order_id = order["id"].as_str().unwrap().to_string();

    let second = client
        .post(format!("{base}/api/v1/booking/checkout"))
        .header("Idempotency-Key", "idem-1")
        .json(&checkout_body)
        .send()
        .await
        .unwrap();
    assert_eq!(second.status(), 201);
    let replay: Value = second.json().await.unwrap();
    assert_eq!(replay["id"], order["id"]);
    assert_eq!(count_rows(&ctx, "orders", "true").await, 1);
    assert_eq!(
        count_rows(&ctx, "outbox", "routing_key = 'order.created'").await,
        1
    );

    let mismatch = client
        .post(format!("{base}/api/v1/booking/checkout"))
        .header("Idempotency-Key", "idem-1")
        .json(&json!({ "hold_token": "different" }))
        .send()
        .await
        .unwrap();
    assert_eq!(mismatch.status(), 409);
    assert_eq!(
        mismatch.json::<Value>().await.unwrap()["code"],
        "idempotency.key_mismatch"
    );

    let missing_key = client
        .post(format!("{base}/api/v1/booking/checkout"))
        .json(&checkout_body)
        .send()
        .await
        .unwrap();
    assert_eq!(missing_key.status(), 400);
    assert_eq!(
        missing_key.json::<Value>().await.unwrap()["code"],
        "booking.idempotency_key_required"
    );

    let status = client
        .get(format!("{base}/api/v1/booking/orders/{order_id}"))
        .send()
        .await
        .unwrap();
    assert_eq!(status.status(), 200);
    let status_body: Value = status.json().await.unwrap();
    assert_eq!(status_body["status"], "pending");
    assert_eq!(status_body["total_cents"], 1500);
}

#[tokio::test]
async fn expired_hold_cannot_checkout() {
    let ctx = TestContext::with_options(TestOptions {
        hold_ttl_seconds: 1,
        ..Default::default()
    })
    .await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 1, 1000).await;
    let auth = user_auth("0711000007", "ID-7");
    let hold = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    tokio::time::sleep(std::time::Duration::from_millis(1200)).await;
    let error = checkout_direct(&ctx, &hold.hold_token, "key-expired", &auth, None)
        .await
        .unwrap_err();
    assert_eq!(error.status(), 409);
    assert_eq!(error.code, "booking.hold_expired");
    assert_eq!(count_rows(&ctx, "orders", "true").await, 0);
    assert_eq!(held_count(&ctx, ticket_type_id).await, 0);
}

#[tokio::test]
async fn conditional_final_sale_prevents_oversell_with_empty_redis() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 1, 1000).await;
    let auth = user_auth("0711000008", "ID-8");

    let hold1 = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    let order1 = match checkout_direct(&ctx, &hold1.hold_token, "key-1", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };

    let mut redis = redis_conn(&ctx).await;
    redis::cmd("FLUSHDB")
        .query_async::<()>(&mut redis)
        .await
        .unwrap();
    let hold2 = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    let order2 = match checkout_direct(&ctx, &hold2.hold_token, "key-2", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    redis::cmd("FLUSHDB")
        .query_async::<()>(&mut redis)
        .await
        .unwrap();

    let (first, second) = tokio::join!(
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order1.id),
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order2.id)
    );
    let outcomes = [first.unwrap(), second.unwrap()];
    assert_eq!(
        outcomes
            .iter()
            .filter(|outcome| **outcome == ConfirmOutcome::Paid)
            .count(),
        1
    );
    assert_eq!(
        outcomes
            .iter()
            .filter(|outcome| **outcome == ConfirmOutcome::Rejected)
            .count(),
        1
    );
    let sold: i32 = sqlx::query_scalar("SELECT sold FROM inventory WHERE ticket_type_id = $1")
        .bind(ticket_type_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(sold, 1);
    assert_eq!(
        count_rows(&ctx, "outbox", "routing_key = 'order.paid'").await,
        1
    );
    assert_eq!(
        count_rows(&ctx, "outbox", "routing_key = 'order.rejected'").await,
        1
    );
}

#[tokio::test]
async fn repeated_payment_succeeded_adds_to_sold_once() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 2, 1000).await;
    let auth = user_auth("0711000009", "ID-9");
    let hold = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    let order = match checkout_direct(&ctx, &hold.hold_token, "key-repeat", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    let message_id = Uuid::new_v4();
    let first = confirm_payment::handle_payment_succeeded(&ctx.state, message_id, None, order.id)
        .await
        .unwrap();
    assert_eq!(first, ConfirmOutcome::Paid);
    let duplicate =
        confirm_payment::handle_payment_succeeded(&ctx.state, message_id, None, order.id)
            .await
            .unwrap();
    assert_eq!(duplicate, ConfirmOutcome::Duplicate);
    let second_message =
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order.id)
            .await
            .unwrap();
    assert_eq!(second_message, ConfirmOutcome::AlreadyFinal);
    let sold: i32 = sqlx::query_scalar("SELECT sold FROM inventory WHERE ticket_type_id = $1")
        .bind(ticket_type_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(sold, 1);
    assert_eq!(
        count_rows(&ctx, "outbox", "routing_key = 'order.paid'").await,
        1
    );
}

#[tokio::test]
async fn payment_after_expiry_is_honoured_or_rejected() {
    let ctx = TestContext::new().await;
    let (event_id, type_a) = seed_standard(&ctx, 1, 1000).await;
    let auth = user_auth("0711000010", "ID-10");
    let hold = place_hold_direct(&ctx, event_id, vec![(type_a, 1)], &auth)
        .await
        .unwrap();
    let order_a = match checkout_direct(&ctx, &hold.hold_token, "key-late-a", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    sqlx::query("UPDATE orders SET expires_at = now() - interval '1 second' WHERE id = $1")
        .bind(order_a.id)
        .execute(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(
        expire_orders::expire_due_orders(&ctx.state).await.unwrap(),
        1
    );
    assert_eq!(held_count(&ctx, type_a).await, 0);
    let late_ok =
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order_a.id)
            .await
            .unwrap();
    assert_eq!(late_ok, ConfirmOutcome::Paid);
    let sold: i32 = sqlx::query_scalar("SELECT sold FROM inventory WHERE ticket_type_id = $1")
        .bind(type_a)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(sold, 1);

    let event_b = Uuid::new_v4();
    let type_b = Uuid::new_v4();
    ctx.seed_event(event_b, "published", false, 1).await;
    ctx.seed_inventory(type_b, event_b, 1, 0, 1000, true).await;
    let auth_b = user_auth("0711000011", "ID-11");
    let hold_b = place_hold_direct(&ctx, event_b, vec![(type_b, 1)], &auth_b)
        .await
        .unwrap();
    let order_b = match checkout_direct(&ctx, &hold_b.hold_token, "key-late-b", &auth_b, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    sqlx::query("UPDATE orders SET expires_at = now() - interval '1 second' WHERE id = $1")
        .bind(order_b.id)
        .execute(&ctx.state.pool)
        .await
        .unwrap();
    expire_orders::expire_due_orders(&ctx.state).await.unwrap();
    sqlx::query("UPDATE inventory SET sold = capacity WHERE ticket_type_id = $1")
        .bind(type_b)
        .execute(&ctx.state.pool)
        .await
        .unwrap();
    let late_rejected =
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order_b.id)
            .await
            .unwrap();
    assert_eq!(late_rejected, ConfirmOutcome::Rejected);
    let reason: String = sqlx::query_scalar(
        "SELECT payload->'data'->>'reason' FROM outbox WHERE routing_key = 'order.rejected' LIMIT 1",
    )
    .fetch_one(&ctx.state.pool)
    .await
    .unwrap();
    assert_eq!(reason, "no_seats");
}

#[tokio::test]
async fn late_payment_rejects_when_other_buyer_holds_seat() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 1, 1000).await;
    let auth_a = user_auth("0711000020", "ID-20");
    let hold_a = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth_a)
        .await
        .unwrap();
    let order_a = match checkout_direct(&ctx, &hold_a.hold_token, "key-late-hold-a", &auth_a, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    sqlx::query("UPDATE orders SET expires_at = now() - interval '1 second' WHERE id = $1")
        .bind(order_a.id)
        .execute(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(
        expire_orders::expire_due_orders(&ctx.state).await.unwrap(),
        1
    );

    let auth_b = user_auth("0711000021", "ID-21");
    let hold_b = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth_b)
        .await
        .unwrap();
    assert_eq!(held_count(&ctx, ticket_type_id).await, 1);

    let late =
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order_a.id)
            .await
            .unwrap();
    assert_eq!(late, ConfirmOutcome::Rejected);
    let sold: i32 = sqlx::query_scalar("SELECT sold FROM inventory WHERE ticket_type_id = $1")
        .bind(ticket_type_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(sold, 0);
    assert_eq!(held_count(&ctx, ticket_type_id).await, 1);
    let reason: String = sqlx::query_scalar(
        "SELECT payload->'data'->>'reason' FROM outbox WHERE routing_key = 'order.rejected' LIMIT 1",
    )
    .fetch_one(&ctx.state.pool)
    .await
    .unwrap();
    assert_eq!(reason, "no_seats");

    let order_b = match checkout_direct(&ctx, &hold_b.hold_token, "key-late-hold-b", &auth_b, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    let paid_b =
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order_b.id)
            .await
            .unwrap();
    assert_eq!(paid_b, ConfirmOutcome::Paid);
    let sold_after: i32 =
        sqlx::query_scalar("SELECT sold FROM inventory WHERE ticket_type_id = $1")
            .bind(ticket_type_id)
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    assert_eq!(sold_after, 1);
}

#[tokio::test]
async fn late_payment_rejects_when_per_id_limit_exceeded() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 2, 1000).await;
    sqlx::query("UPDATE booking_events SET per_id_limit = 1 WHERE event_id = $1")
        .bind(event_id)
        .execute(&ctx.state.pool)
        .await
        .unwrap();
    let auth = user_auth("0711000022", "ID-22");
    let hold_a = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    let order_a = match checkout_direct(&ctx, &hold_a.hold_token, "key-limit-a", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    sqlx::query("UPDATE orders SET expires_at = now() - interval '1 second' WHERE id = $1")
        .bind(order_a.id)
        .execute(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(
        expire_orders::expire_due_orders(&ctx.state).await.unwrap(),
        1
    );

    let hold_b = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    let order_b = match checkout_direct(&ctx, &hold_b.hold_token, "key-limit-b", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    let paid_b =
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order_b.id)
            .await
            .unwrap();
    assert_eq!(paid_b, ConfirmOutcome::Paid);

    let late =
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order_a.id)
            .await
            .unwrap();
    assert_eq!(late, ConfirmOutcome::Rejected);
    let sold: i32 = sqlx::query_scalar("SELECT sold FROM inventory WHERE ticket_type_id = $1")
        .bind(ticket_type_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(sold, 1);
    let reason: String = sqlx::query_scalar(
        "SELECT payload->'data'->>'reason' FROM outbox WHERE routing_key = 'order.rejected' LIMIT 1",
    )
    .fetch_one(&ctx.state.pool)
    .await
    .unwrap();
    assert_eq!(reason, "no_seats");
}

#[tokio::test]
async fn event_cancellation_releases_holds_and_rejects_late_payment() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 2, 1000).await;
    let auth = user_auth("0711000012", "ID-12");
    let hold_a = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    let order = match checkout_direct(&ctx, &hold_a.hold_token, "key-cancel", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    let hold_b = place_hold_direct(
        &ctx,
        event_id,
        vec![(ticket_type_id, 1)],
        &user_auth("0711000098", "ID-98"),
    )
    .await
    .unwrap();
    assert_eq!(held_count(&ctx, ticket_type_id).await, 2);

    let envelope = EventEnvelope::new(
        "event.cancelled",
        event_id.to_string(),
        Some(2),
        None,
        json!({ "event_id": event_id, "reason": "test" }),
    );
    broker::handle_envelope(&ctx.state, &envelope)
        .await
        .unwrap();
    assert_eq!(held_count(&ctx, ticket_type_id).await, 0);
    assert!(!hold_b.hold_token.is_empty());

    let new_hold = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap_err();
    assert_eq!(new_hold.code, "booking.event_unavailable");

    let result =
        confirm_payment::handle_payment_succeeded(&ctx.state, Uuid::new_v4(), None, order.id)
            .await
            .unwrap();
    assert_eq!(result, ConfirmOutcome::Rejected);
    let reason: String = sqlx::query_scalar(
        "SELECT payload->'data'->>'reason' FROM outbox WHERE routing_key = 'order.rejected' LIMIT 1",
    )
    .fetch_one(&ctx.state.pool)
    .await
    .unwrap();
    assert_eq!(reason, "event_cancelled");
    let sold: i32 = sqlx::query_scalar("SELECT sold FROM inventory WHERE ticket_type_id = $1")
        .bind(ticket_type_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(sold, 0);
}

#[tokio::test]
async fn capacity_rpc_refuses_reduction_below_sold_plus_held() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let ticket_type_id = Uuid::new_v4();
    ctx.seed_event(event_id, "published", false, 1).await;
    ctx.seed_inventory(ticket_type_id, event_id, 10, 5, 1000, true)
        .await;
    let auth = user_auth("0711000013", "ID-13");
    place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 2)], &auth)
        .await
        .unwrap();
    assert_eq!(held_count(&ctx, ticket_type_id).await, 2);

    let refused = rpc::check_capacity(
        &ctx.state,
        CapacityCheckRequest {
            event_id: event_id.to_string(),
            ticket_type_id: ticket_type_id.to_string(),
            proposed_capacity: 6,
            request_id: Uuid::new_v4().to_string(),
        },
    )
    .await
    .unwrap();
    assert!(!refused.allowed);
    assert_eq!(refused.current_sold, 5);
    assert_eq!(refused.current_held, 2);

    let base = ctx.spawn_http().await;
    let response = reqwest::Client::new()
        .post(format!("{base}/internal/rpc/capacity-check"))
        .json(&json!({
            "event_id": event_id,
            "ticket_type_id": ticket_type_id,
            "proposed_capacity": 7,
            "request_id": Uuid::new_v4()
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), 200);
    let body: Value = response.json().await.unwrap();
    assert_eq!(body["allowed"], true);
    let capacity: i32 =
        sqlx::query_scalar("SELECT capacity FROM inventory WHERE ticket_type_id = $1")
            .bind(ticket_type_id)
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    assert_eq!(capacity, 7);
}

#[tokio::test]
async fn outbox_crash_recovery_publishes_committed_message() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 1, 1000).await;
    let auth = user_auth("0711000014", "ID-14");
    let hold = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 1)], &auth)
        .await
        .unwrap();
    let order = match checkout_direct(&ctx, &hold.hold_token, "key-outbox", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected order"),
    };
    assert_eq!(count_rows(&ctx, "outbox", "published_at IS NULL").await, 1);

    let channel = ctx.state.rabbit.create_channel().await.unwrap();
    let test_queue = format!("booking.test.outbox.{}", Uuid::new_v4().simple());
    channel
        .queue_declare(
            &test_queue,
            QueueDeclareOptions::default(),
            FieldTable::default(),
        )
        .await
        .unwrap();
    channel
        .queue_bind(
            &test_queue,
            &ctx.exchange,
            "order.created",
            QueueBindOptions::default(),
            FieldTable::default(),
        )
        .await
        .unwrap();

    let published = broker::publish_pending_once(&ctx.state).await.unwrap();
    assert!(published >= 1);
    assert_eq!(
        count_rows(&ctx, "outbox", "published_at IS NOT NULL").await,
        1
    );

    let mut received = None;
    for _ in 0..20 {
        if let Some(message) = channel
            .basic_get(&test_queue, BasicGetOptions::default())
            .await
            .unwrap()
        {
            received = Some(message);
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    let message = received.expect("order.created delivered to broker");
    let payload: Value = serde_json::from_slice(&message.delivery.data).unwrap();
    assert_eq!(payload["event_type"], "order.created");
    assert_eq!(payload["data"]["order_id"], order.id.to_string());
}

#[tokio::test]
async fn inbox_deduplicates_repeated_and_ignores_out_of_order_messages() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let starts_at = chrono::Utc::now().to_rfc3339();
    let ends_at = (chrono::Utc::now() + chrono::Duration::hours(1)).to_rfc3339();
    let published_v1 = EventEnvelope::new(
        "event.published",
        event_id.to_string(),
        Some(1),
        None,
        json!({
            "event_id": event_id,
            "org_id": Uuid::new_v4(),
            "name": "Old",
            "starts_at": starts_at,
            "ends_at": ends_at,
            "is_free": false
        }),
    );
    broker::handle_envelope(&ctx.state, &published_v1)
        .await
        .unwrap();

    let updated_v2 = EventEnvelope::new(
        "event.updated",
        event_id.to_string(),
        Some(2),
        None,
        json!({
            "event_id": event_id,
            "name": "New",
            "starts_at": starts_at,
            "ends_at": ends_at
        }),
    );
    broker::handle_envelope(&ctx.state, &updated_v2)
        .await
        .unwrap();
    broker::handle_envelope(&ctx.state, &updated_v2)
        .await
        .unwrap();

    let stale = EventEnvelope::new(
        "event.published",
        event_id.to_string(),
        Some(1),
        None,
        json!({
            "event_id": event_id,
            "org_id": Uuid::new_v4(),
            "name": "Stale",
            "starts_at": starts_at,
            "ends_at": ends_at,
            "is_free": false
        }),
    );
    broker::handle_envelope(&ctx.state, &stale).await.unwrap();

    let name: String = sqlx::query_scalar("SELECT name FROM booking_events WHERE event_id = $1")
        .bind(event_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    let version: i64 = sqlx::query_scalar("SELECT version FROM booking_events WHERE event_id = $1")
        .bind(event_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(name, "New");
    assert_eq!(version, 2);
    assert_eq!(count_rows(&ctx, "inbox", "true").await, 3);
}

#[tokio::test]
async fn auth_rejects_invalid_and_expired_tokens_and_handles_guest_passport() {
    let ctx = TestContext::with_options(TestOptions {
        auth_disabled: false,
        ..Default::default()
    })
    .await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 5, 1000).await;
    let base = ctx.spawn_http().await;
    let client = reqwest::Client::new();
    let body = json!({
        "event_id": event_id,
        "items": [{ "ticket_type_id": ticket_type_id, "quantity": 1 }]
    });

    let missing = client
        .post(format!("{base}/api/v1/booking/holds"))
        .json(&body)
        .send()
        .await
        .unwrap();
    assert_eq!(missing.status(), 401);
    let missing_body: Value = missing.json().await.unwrap();
    assert_eq!(missing_body["code"], "booking.unauthenticated");
    assert!(missing_body["request_id"].as_str().is_some());

    let invalid = client
        .post(format!("{base}/api/v1/booking/holds"))
        .header("Authorization", "Bearer not-a-jwt")
        .json(&body)
        .send()
        .await
        .unwrap();
    assert_eq!(invalid.status(), 401);
    assert_eq!(
        invalid.json::<Value>().await.unwrap()["code"],
        "booking.invalid_token"
    );

    let expired_token = jwt_token_expired(json!({
        "sub": "guest-expired",
        "kind": "guest",
        "phone": "0712000000"
    }));
    let expired = client
        .post(format!("{base}/api/v1/booking/holds"))
        .header("Authorization", format!("Bearer {expired_token}"))
        .json(&body)
        .send()
        .await
        .unwrap();
    assert_eq!(expired.status(), 401);

    let token = jwt_token(json!({
        "sub": "guest-1",
        "kind": "guest",
        "phone": "0712345678",
        "passport_number": "P-12345"
    }));
    let placed = client
        .post(format!("{base}/api/v1/booking/holds"))
        .header("Authorization", format!("Bearer {token}"))
        .json(&body)
        .send()
        .await
        .unwrap();
    assert_eq!(placed.status(), 201);
    let held: Value = placed.json().await.unwrap();
    let hold_token = held["hold_token"].as_str().unwrap().to_string();

    let wrong_phone = client
        .post(format!("{base}/api/v1/booking/checkout"))
        .header("Authorization", format!("Bearer {token}"))
        .header("Idempotency-Key", "guest-wrong-phone")
        .json(&json!({
            "hold_token": hold_token,
            "guest": { "phone": "0700000000", "national_id": "P-12345" }
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(wrong_phone.status(), 403);
    assert_eq!(
        wrong_phone.json::<Value>().await.unwrap()["code"],
        "booking.guest_phone_mismatch"
    );

    let checkout = client
        .post(format!("{base}/api/v1/booking/checkout"))
        .header("Authorization", format!("Bearer {token}"))
        .header("Idempotency-Key", "guest-passport")
        .json(&json!({
            "hold_token": hold_token,
            "guest": {
                "phone": "0712345678",
                "national_id": "P-12345",
                "email": "guest@example.test"
            }
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(checkout.status(), 201);
    let order: Value = checkout.json().await.unwrap();
    assert_eq!(order["status"], "pending");
}

#[tokio::test]
async fn five_hundred_parallel_buyers_for_fifty_seats() {
    let ctx = TestContext::new().await;
    let (event_id, ticket_type_id) = seed_standard(&ctx, 50, 1000).await;
    let base = ctx.spawn_http().await;
    let client = reqwest::Client::new();
    let url = format!("{base}/api/v1/booking/holds");

    let futures = (0..500).map(|_| {
        let client = client.clone();
        let url = url.clone();
        async move {
            let response = client
                .post(&url)
                .header("X-Request-Id", Uuid::new_v4().to_string())
                .json(&json!({
                    "event_id": event_id,
                    "items": [{ "ticket_type_id": ticket_type_id, "quantity": 1 }]
                }))
                .send()
                .await
                .expect("hold request sent");
            let status = response.status().as_u16();
            let body: Value = response.json().await.unwrap_or_default();
            (status, body)
        }
    });
    let results = futures::future::join_all(futures).await;
    let created = results.iter().filter(|(status, _)| *status == 201).count();
    let conflict = results.iter().filter(|(status, _)| *status == 409).count();
    assert_eq!(created, 50);
    assert_eq!(conflict, 450);
    for (status, body) in results.iter().filter(|(status, _)| *status == 409) {
        assert_eq!(*status, 409);
        assert_eq!(body["code"], "booking.seat_unavailable");
    }
    assert_eq!(held_count(&ctx, ticket_type_id).await, 50);
}

#[tokio::test]
async fn malformed_message_is_dead_lettered() {
    let ctx = TestContext::new().await;
    let consumer = tokio::spawn(broker::run_consumer(ctx.state.clone()));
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
    let consumer = tokio::spawn(broker::run_consumer(ctx.state.clone()));
    let envelope = EventEnvelope::new(
        "payment.succeeded",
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
