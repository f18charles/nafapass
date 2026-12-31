from __future__ import annotations

import time
import uuid

from tests.harness import (
    psql,
    redis_cli,
    sql_literal,
    unique_phone,
    uuid_value,
    wait_until,
)
from tests.schema import validate_event_message


def _collect_events(stack, queue: str, expected_types: set[str]) -> list[dict]:
    captured: list[dict] = []
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        captured.extend(stack.rabbit.messages(queue, count=500))
        if expected_types <= {event.get("event_type") for event in captured}:
            return captured
        time.sleep(0.2)
    found = {event.get("event_type") for event in captured}
    raise AssertionError(f"expected events {expected_types}, captured {found}")


def _update_event_to_past(event_id: str) -> None:
    psql(
        "UPDATE events.events SET starts_at = now() - interval '2 hours', "
        "ends_at = now() - interval '1 hour' WHERE id = "
        f"{sql_literal(event_id)}::uuid"
    )


def test_paid_event_happy_path_to_payout_and_deposit_return(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    capture_queue = f"e2e.capture.{uuid_value()}"
    stack.rabbit.create_capture(capture_queue)
    try:
        setup = client.setup_published_event(
            event_name="Paid Happy Path",
            price_cents=10000,
            capacity=2000,
        )
        event = setup["event"]
        guest_token = client.guest_token(unique_phone())
        client.wait_notification_sent("guest_otp")

        purchase = client.hold_and_checkout(
            guest_token, event, email=f"buyer-{uuid.uuid4().hex[:8]}@example.com"
        )
        order = purchase["order"]
        assert order["status"] == "pending"
        assert order["total_cents"] == 10000
        order_id = order["id"]
        client.wait_invoice(order_id)

        payment = client.start_payment(order_id, 10000, guest_token)
        assert payment["status"] == "pending"
        client.wait_order_status(order_id, "paid")
        ticket_id, ticket_code = client.wait_ticket(order_id)
        client.wait_notification_sent("tickets_issued")

        first_scan = client.request(
            "ticketing",
            "POST",
            "/api/v1/ticketing/check-in",
            {"code": ticket_code, "event_id": event["event_id"]},
            token=setup["staff"]["token"],
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert first_scan.status == 200, first_scan.text
        assert first_scan.json["status"] == "admitted"
        second_scan = client.request(
            "ticketing",
            "POST",
            "/api/v1/ticketing/check-in",
            {"code": ticket_code, "event_id": event["event_id"]},
            token=setup["staff"]["token"],
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert second_scan.json["status"] == "already_used"
        assert ticket_id

        _update_event_to_past(event["event_id"])
        wait_until(
            lambda: psql(
                "SELECT count(*) FROM billing.payouts WHERE event_id = "
                f"{sql_literal(event['event_id'])}::uuid AND status = 'pending_approval'"
            )
            == "1",
            "pending payout after event.completed",
            timeout=30,
        )
        payouts = client.request(
            "billing",
            "GET",
            f"/api/v1/billing/payouts?event_id={event['event_id']}",
            token=setup["admin_token"],
        )
        assert payouts.status == 200, payouts.text
        assert len(payouts.json) == 1
        payout = payouts.json[0]
        assert payout["gross_cents"] == 10000
        assert payout["refunds_cents"] == 0
        assert payout["fee_cents"] == 1000
        assert payout["deposit_cents"] == 1_000_000
        assert payout["net_cents"] == 1_009_000

        approve = client.request(
            "billing",
            "POST",
            f"/api/v1/billing/payouts/{payout['id']}/approve",
            token=setup["admin_token"],
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert approve.status == 202, approve.text
        assert approve.json["status"] == "approved"
        deposit = client.request(
            "billing",
            "GET",
            f"/api/v1/billing/deposits?event_id={event['event_id']}",
            token=setup["organiser"]["token"],
        )
        assert deposit.status == 200, deposit.text
        assert deposit.json["state"] == "returned"
        assert deposit.json["returned_cents"] == 1_000_000

        captured = _collect_events(
            stack,
            capture_queue,
            {
                "event.published",
                "message.requested",
                "order.created",
                "payment.succeeded",
                "order.paid",
                "tickets.issued",
                "event.completed",
            },
        )
        for message in captured:
            validate_event_message(message)
    finally:
        stack.rabbit.delete_queue(capture_queue)


def test_event_cancellation_refunds_voids_tickets_and_returns_deposit(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    capture_queue = f"e2e.capture.{uuid_value()}"
    stack.rabbit.create_capture(capture_queue)
    try:
        setup = client.setup_published_event(
            event_name="Cancellation Flow",
            price_cents=10000,
            capacity=2000,
        )
        event = setup["event"]

        # Buyer A: confirmed payment and issued ticket.
        buyer_a_token = client.guest_token(unique_phone())
        purchase_a = client.hold_and_checkout(
            buyer_a_token, event, email=f"buyer-a-{uuid.uuid4().hex[:8]}@example.com"
        )
        order_a = purchase_a["order"]["id"]
        client.wait_invoice(order_a)
        client.start_payment(order_a, 10000, buyer_a_token)
        client.wait_order_status(order_a, "paid")
        _, ticket_a_code = client.wait_ticket(order_a)
        client.wait_notification_sent("tickets_issued")

        # Buyer B: pending payment that succeeds after cancellation.
        buyer_b_token = client.guest_token(unique_phone())
        purchase_b = client.hold_and_checkout(
            buyer_b_token, event, email=f"buyer-b-{uuid.uuid4().hex[:8]}@example.com"
        )
        order_b = purchase_b["order"]["id"]
        client.wait_invoice(order_b)
        client.configure_fake(mode="delayed", delay_ms=3000)
        pending_b = client.start_payment(order_b, 10000, buyer_b_token)
        assert pending_b["status"] == "pending"

        # Buyer C: unconverted hold must be released by cancellation.
        buyer_c_token = client.guest_token(unique_phone())
        hold_c = client.request(
            "booking",
            "POST",
            "/api/v1/booking/holds",
            {
                "event_id": event["event_id"],
                "items": [{"ticket_type_id": event["ticket_type_id"], "quantity": 1}],
            },
            token=buyer_c_token,
        )
        assert hold_c.status == 201, hold_c.text
        hold_c_token = hold_c.json["hold_token"]

        cancelled = client.request(
            "events",
            "POST",
            f"/api/v1/events/events/{event['event_id']}/cancel",
            {"reason": "venue closed"},
            token=setup["organiser"]["token"],
        )
        assert cancelled.status == 200, cancelled.text

        wait_until(
            lambda: psql(
                "SELECT status FROM booking.booking_events WHERE event_id = "
                f"{sql_literal(event['event_id'])}::uuid"
            )
            == "cancelled",
            "booking event cancellation",
        )
        wait_until(
            lambda: redis_cli("EXISTS", f"booking:hold:{hold_c_token}") == "0",
            "pending hold release on cancellation",
        )
        after_cancel = client.request(
            "booking",
            "POST",
            "/api/v1/booking/checkout",
            {
                "hold_token": hold_c_token,
                "guest": {"email": "buyer-c@example.com"},
            },
            token=buyer_c_token,
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert after_cancel.status == 409, after_cancel.text

        wait_until(
            lambda: psql(
                "SELECT status FROM billing.refunds WHERE order_id = "
                f"{sql_literal(order_a)}::uuid ORDER BY created_at DESC LIMIT 1"
            )
            == "completed",
            "confirmed buyer refund completed",
            timeout=30,
        )
        wait_until(
            lambda: psql(
                "SELECT status FROM billing.refunds WHERE order_id = "
                f"{sql_literal(order_b)}::uuid ORDER BY created_at DESC LIMIT 1"
            )
            == "completed",
            "late pending payment refund completed",
            timeout=30,
        )
        wait_until(
            lambda: psql(
                "SELECT status FROM ticketing.tickets WHERE order_id = "
                f"{sql_literal(order_a)}::uuid"
            )
            == "void",
            "ticket voided on cancellation",
        )
        client.wait_notification_sent("refund_completed")
        wait_until(
            lambda: psql(
                "SELECT count(*) FROM notifications.deliveries WHERE template = 'event_cancelled' "
                "AND status = 'sent'"
            )
            != "0",
            "event cancellation notification",
        )

        deposit = client.request(
            "billing",
            "GET",
            f"/api/v1/billing/deposits?event_id={event['event_id']}",
            token=setup["organiser"]["token"],
        )
        assert deposit.status == 200, deposit.text
        assert deposit.json["state"] == "returned"
        assert deposit.json["returned_cents"] == 500_000
        assert deposit.json["shortfall_cents"] == 0

        payouts = client.request(
            "billing",
            "GET",
            f"/api/v1/billing/payouts?event_id={event['event_id']}",
            token=setup["admin_token"],
        )
        assert payouts.status == 200 and payouts.json == []

        void_scan = client.request(
            "ticketing",
            "POST",
            "/api/v1/ticketing/check-in",
            {"code": ticket_a_code, "event_id": event["event_id"]},
            token=setup["staff"]["token"],
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert void_scan.status == 200, void_scan.text
        assert void_scan.json["status"] == "void"

        captured = _collect_events(
            stack,
            capture_queue,
            {
                "event.published",
                "order.created",
                "payment.succeeded",
                "order.paid",
                "tickets.issued",
                "event.cancelled",
                "refund.completed",
            },
        )
        for message in captured:
            validate_event_message(message)
        refunds = [message for message in captured if message["event_type"] == "refund.completed"]
        assert {message["data"]["order_id"] for message in refunds} >= {order_a, order_b}
    finally:
        stack.rabbit.delete_queue(capture_queue)
