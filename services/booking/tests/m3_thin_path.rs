mod common;

use booking::adapters::broker;
use booking::app::checkout::CheckoutOutcome;
use booking::domain::message::EventEnvelope;
use booking::domain::order::OrderStatus;
use common::*;
use serde_json::{json, Value};
use uuid::Uuid;

#[tokio::test]
async fn free_checkout_marks_paid_and_emits_order_paid() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let ticket_type_id = Uuid::new_v4();
    ctx.seed_event(event_id, "published", true, 1).await;
    ctx.seed_inventory(ticket_type_id, event_id, 5, 0, 0, true)
        .await;
    let auth = user_auth("0712000001", "FREE-ID-1");
    let hold = place_hold_direct(&ctx, event_id, vec![(ticket_type_id, 2)], &auth)
        .await
        .unwrap();
    let order = match checkout_direct(&ctx, &hold.hold_token, "free-key", &auth, None)
        .await
        .unwrap()
    {
        CheckoutOutcome::Created(order) => order,
        _ => panic!("expected created order"),
    };
    assert_eq!(order.status, OrderStatus::Paid);
    assert_eq!(order.total_cents, 0);

    let sold: i32 = sqlx::query_scalar("SELECT sold FROM inventory WHERE ticket_type_id = $1")
        .bind(ticket_type_id)
        .fetch_one(&ctx.state.pool)
        .await
        .unwrap();
    assert_eq!(sold, 2);
    assert_eq!(
        count_rows(&ctx, "outbox", "routing_key = 'order.paid'").await,
        1
    );
    assert_eq!(
        count_rows(&ctx, "outbox", "routing_key = 'order.created'").await,
        0
    );
    let payload: Value =
        sqlx::query_scalar("SELECT payload FROM outbox WHERE routing_key = 'order.paid' LIMIT 1")
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    assert_eq!(payload["event_type"], "order.paid");
    assert_eq!(payload["data"]["order_id"], order.id.to_string());
    assert_eq!(payload["data"]["event_id"], event_id.to_string());
    assert_eq!(payload["data"]["items"][0]["quantity"], 2);
}

#[tokio::test]
async fn event_messages_sync_ticket_types_into_inventory() {
    let ctx = TestContext::new().await;
    let event_id = Uuid::new_v4();
    let ticket_type_id = Uuid::new_v4();
    let starts_at = "2026-12-31T18:00:00Z";
    let ends_at = "2026-12-31T20:00:00Z";
    let published = EventEnvelope::new(
        "event.published",
        event_id.to_string(),
        Some(1),
        None,
        json!({
            "event_id": event_id,
            "org_id": Uuid::new_v4(),
            "name": "Free Show",
            "venue_name": "Main Hall",
            "starts_at": starts_at,
            "ends_at": ends_at,
            "is_free": true,
            "ticket_types": [{
                "id": ticket_type_id,
                "name": "General",
                "price_cents": 0,
                "currency_code": "KES",
                "capacity": 10,
                "on_sale_from": starts_at,
                "on_sale_to": ends_at,
                "on_sale": true
            }],
            "staff_user_ids": []
        }),
    );
    broker::handle_envelope(&ctx.state, &published)
        .await
        .unwrap();
    let (capacity, price_cents, on_sale): (i32, i64, bool) = sqlx::query_as(
        "SELECT capacity, price_cents, on_sale FROM inventory WHERE ticket_type_id = $1",
    )
    .bind(ticket_type_id)
    .fetch_one(&ctx.state.pool)
    .await
    .unwrap();
    assert_eq!(capacity, 10);
    assert_eq!(price_cents, 0);
    assert!(on_sale);

    let updated = EventEnvelope::new(
        "event.updated",
        event_id.to_string(),
        Some(2),
        None,
        json!({
            "event_id": event_id,
            "name": "Free Show",
            "venue_name": "Main Hall",
            "starts_at": starts_at,
            "ends_at": ends_at,
            "ticket_types": [{
                "id": ticket_type_id,
                "name": "General",
                "price_cents": 0,
                "currency_code": "KES",
                "capacity": 7,
                "on_sale_from": starts_at,
                "on_sale_to": ends_at,
                "on_sale": true
            }],
            "staff_user_ids": []
        }),
    );
    broker::handle_envelope(&ctx.state, &updated).await.unwrap();
    let capacity: i32 =
        sqlx::query_scalar("SELECT capacity FROM inventory WHERE ticket_type_id = $1")
            .bind(ticket_type_id)
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    assert_eq!(capacity, 7);

    let removed = EventEnvelope::new(
        "event.updated",
        event_id.to_string(),
        Some(3),
        None,
        json!({
            "event_id": event_id,
            "name": "Free Show",
            "venue_name": "Main Hall",
            "starts_at": starts_at,
            "ends_at": ends_at,
            "ticket_types": [],
            "staff_user_ids": []
        }),
    );
    broker::handle_envelope(&ctx.state, &removed).await.unwrap();
    let on_sale: bool =
        sqlx::query_scalar("SELECT on_sale FROM inventory WHERE ticket_type_id = $1")
            .bind(ticket_type_id)
            .fetch_one(&ctx.state.pool)
            .await
            .unwrap();
    assert!(!on_sale);
}
