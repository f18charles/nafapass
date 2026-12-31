from __future__ import annotations

import json
import time

from tests.harness import (
    psql,
    redis_flushall,
    sql_literal,
    unique_phone,
    uuid_value,
    wait_until,
)
from tests.schema import validate_event_message


def _collect_event(stack, queue: str, message_id: str, timeout: float = 20.0) -> dict:
    captured: list[dict] = []
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        captured.extend(stack.rabbit.messages(queue, count=500))
        for event in captured:
            if event.get("message_id") == message_id:
                return event
        time.sleep(0.2)
    raise AssertionError(f"message {message_id} not captured from {queue}")


def test_redis_flush_before_confirmation_still_prevents_overselling(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    setup = client.setup_published_event(
        event_name="One Seat Race",
        price_cents=10000,
        capacity=1,
    )
    event = setup["event"]
    token_a = client.guest_token(unique_phone())
    token_b = client.guest_token(unique_phone())

    purchase_a = client.hold_and_checkout(token_a, event, email="buyer-a@example.com")
    order_a = purchase_a["order"]["id"]
    client.wait_invoice(order_a)

    # Simulate Redis losing all holds after order A is pending.
    redis_flushall()

    purchase_b = client.hold_and_checkout(token_b, event, email="buyer-b@example.com")
    order_b = purchase_b["order"]["id"]
    client.wait_invoice(order_b)
    redis_flushall()

    client.start_payment(order_a, 10000, token_a)
    client.start_payment(order_b, 10000, token_b)

    def terminal_orders() -> dict[str, str] | None:
        rows = psql(
            "SELECT id::text || '|' || status FROM booking.orders WHERE id IN "
            f"({sql_literal(order_a)}::uuid, {sql_literal(order_b)}::uuid)"
        )
        orders = dict(line.split("|", 1) for line in rows.splitlines() if line)
        values = list(orders.values())
        if len(orders) == 2 and values.count("paid") == 1 and any(
            item in {"rejected", "refunded"} for item in values
        ):
            return orders
        return None

    orders = wait_until(terminal_orders, "one paid and one rejected order", timeout=30)
    assert sum(1 for status in orders.values() if status == "paid") == 1
    sold = psql(
        "SELECT sold FROM booking.inventory WHERE ticket_type_id = "
        f"{sql_literal(event['ticket_type_id'])}::uuid"
    )
    assert sold == "1"
    tickets = psql(
        "SELECT count(*) FROM ticketing.tickets WHERE event_id = "
        f"{sql_literal(event['event_id'])}::uuid"
    )
    assert tickets == "1"
    rejected_id = next(order_id for order_id, status in orders.items() if status != "paid")
    wait_until(
        lambda: psql(
            "SELECT status FROM billing.refunds WHERE order_id = "
            f"{sql_literal(rejected_id)}::uuid ORDER BY created_at DESC LIMIT 1"
        )
        == "completed",
        "rejected order refund completed",
        timeout=30,
    )


def test_duplicate_callbacks_settle_once_and_issue_one_ticket(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    capture_queue = f"e2e.capture.{uuid_value()}"
    stack.rabbit.create_capture(capture_queue)
    try:
        setup = client.setup_published_event(
            event_name="Duplicate Callback",
            price_cents=10000,
            capacity=100,
        )
        event = setup["event"]
        token = client.guest_token(unique_phone())
        purchase = client.hold_and_checkout(token, event, email="dup@example.com")
        order_id = purchase["order"]["id"]
        client.wait_invoice(order_id)
        client.configure_fake(mode="duplicate", duplicate_count=5)
        client.start_payment(order_id, 10000, token)
        client.wait_order_status(order_id, "paid")
        client.wait_ticket(order_id)
        client.wait_notification_sent("tickets_issued")
        time.sleep(1)

        assert psql(
            "SELECT count(*) FROM billing.payments WHERE order_id = "
            f"{sql_literal(order_id)}::uuid AND status = 'succeeded'"
        ) == "1"
        assert psql(
            "SELECT count(*) FROM billing.invoices WHERE order_id = "
            f"{sql_literal(order_id)}::uuid AND status = 'settled'"
        ) == "1"
        assert psql(
            "SELECT count(*) FROM ticketing.tickets WHERE order_id = "
            f"{sql_literal(order_id)}::uuid"
        ) == "1"
        assert psql(
            "SELECT count(*) FROM notifications.deliveries WHERE template = 'tickets_issued'"
        ) == "1"
        captured = []
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            captured.extend(stack.rabbit.messages(capture_queue, count=500))
            if any(
                item.get("event_type") == "order.paid"
                and item.get("data", {}).get("order_id") == order_id
                for item in captured
            ):
                break
            time.sleep(0.2)
        order_paid = [
            item
            for item in captured
            if item.get("event_type") == "order.paid"
            and item.get("data", {}).get("order_id") == order_id
        ]
        assert len(order_paid) == 1
    finally:
        stack.rabbit.delete_queue(capture_queue)


def test_lost_callback_recovers_via_reconciliation(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    setup = client.setup_published_event(
        event_name="Lost Callback",
        price_cents=10000,
        capacity=100,
    )
    event = setup["event"]
    token = client.guest_token(unique_phone())
    purchase = client.hold_and_checkout(token, event, email="lost@example.com")
    order_id = purchase["order"]["id"]
    client.wait_invoice(order_id)
    client.configure_fake(mode="lost")
    payment = client.start_payment(order_id, 10000, token)
    assert payment["status"] == "pending"
    provider_ref = psql(
        "SELECT provider_ref FROM billing.payments WHERE order_id = "
        f"{sql_literal(order_id)}::uuid ORDER BY created_at DESC LIMIT 1"
    )
    assert provider_ref
    assert psql(
        "SELECT count(*) FROM billing.callbacks WHERE payment_ref = "
        f"{sql_literal(provider_ref)}"
    ) == "0"
    client.wait_order_status(order_id, "paid", timeout=30)
    client.wait_ticket(order_id, timeout=30)
    assert psql(
        "SELECT count(*) FROM billing.payments WHERE order_id = "
        f"{sql_literal(order_id)}::uuid AND status = 'succeeded'"
    ) == "1"


def test_outbox_message_survives_service_restart(clean_stack) -> None:
    stack = clean_stack
    capture_queue = f"e2e.capture.{uuid_value()}"
    stack.rabbit.create_capture(capture_queue)
    try:
        message_id = uuid_value()
        event_id = uuid_value()
        envelope = {
            "message_id": message_id,
            "event_type": "event.completed",
            "version": 1,
            "occurred_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "aggregate_id": event_id,
            "aggregate_version": 1,
            "data": {"event_id": event_id},
        }
        validate_event_message(envelope)
        payload = json.dumps(envelope, separators=(",", ":"))
        psql(
            "INSERT INTO events.outbox (routing_key, payload) VALUES "
            f"('event.completed', {sql_literal(payload)}::jsonb)"
        )
        stack.restart_service("events")
        captured = _collect_event(stack, capture_queue, message_id)
        validate_event_message(captured)
        wait_until(
            lambda: psql(
                "SELECT count(*) FROM events.outbox WHERE payload->>'message_id' = "
                f"{sql_literal(message_id)} AND published_at IS NOT NULL"
            )
            == "1",
            "outbox message marked published after restart",
        )
    finally:
        stack.rabbit.delete_queue(capture_queue)
