from __future__ import annotations

import time
import uuid
from datetime import datetime, timedelta, timezone

from tests.harness import (
    psql,
    sql_literal,
    ticket_link_token,
    unique_email,
    unique_phone,
    uuid_value,
    wait_until,
)
from tests.schema import validate_event_message


def _iso(value: datetime) -> str:
    return value.astimezone(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _collect_events(stack, queue: str, expected_types: set[str]) -> list[dict]:
    captured: list[dict] = []
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        captured.extend(stack.rabbit.messages(queue, count=500))
        found = {event.get("event_type") for event in captured}
        if expected_types <= found:
            return captured
        time.sleep(0.2)
    found = {event.get("event_type") for event in captured}
    raise AssertionError(f"expected events {expected_types}, captured {found}")


def test_thin_path_free_ticket_end_to_end(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    capture_queue = f"e2e.capture.{uuid_value()}"
    stack.rabbit.create_capture(capture_queue)
    try:
        admin_token, _ = client.create_admin(unique_email("admin"))
        organiser = client.create_organiser(admin_token, "Thin Path Events")
        staff = client.add_staff(organiser)

        now = datetime.now(timezone.utc)
        event = client.create_event(
            organiser["token"],
            name="Thin <script>alert(1)</script> Show",
            price_cents=0,
            capacity=5,
            starts_at=_iso(now + timedelta(hours=1)),
            ends_at=_iso(now + timedelta(hours=2)),
            on_sale_from=_iso(now - timedelta(hours=1)),
            on_sale_to=_iso(now + timedelta(days=1)),
        )

        assign = client.request(
            "events",
            "POST",
            f"/api/v1/events/events/{event['event_id']}/staff",
            {"user_id": staff["user_id"]},
            token=organiser["token"],
        )
        assert assign.status == 201, assign.text

        publish_request_id = uuid_value()
        published = client.request(
            "events",
            "POST",
            f"/api/v1/events/events/{event['event_id']}/publish",
            token=organiser["token"],
            request_id=publish_request_id,
        )
        assert published.status == 200, published.text
        client.wait_event_projected(event["event_id"], event["ticket_type_id"])
        wait_until(
            lambda: psql(
                "SELECT count(*) FROM ticketing.event_staff WHERE event_id = "
                f"{sql_literal(event['event_id'])}::uuid"
            )
            == "1",
            "staff projection into Ticketing",
        )

        phone = unique_phone()
        otp_request_id = uuid_value()
        guest_token = client.guest_token(phone, request_id=otp_request_id)
        client.wait_notification_sent("guest_otp")

        hold = client.request(
            "booking",
            "POST",
            "/api/v1/booking/holds",
            {
                "event_id": event["event_id"],
                "items": [{"ticket_type_id": event["ticket_type_id"], "quantity": 1}],
            },
            token=guest_token,
        )
        assert hold.status == 201, hold.text
        hold_token = hold.json["hold_token"]

        checkout_request_id = uuid_value()
        email = f"buyer-{uuid.uuid4().hex[:8]}@example.com"
        checkout = client.request(
            "booking",
            "POST",
            "/api/v1/booking/checkout",
            {
                "hold_token": hold_token,
                "guest": {"national_id": "ID-E2E-1", "email": email},
            },
            token=guest_token,
            headers={"Idempotency-Key": str(uuid.uuid4())},
            request_id=checkout_request_id,
        )
        assert checkout.status == 201, checkout.text
        assert checkout.json["status"] == "paid"
        assert checkout.json["total_cents"] == 0
        order_id = checkout.json["id"]

        ticket = wait_until(
            lambda: _ticket_row(order_id),
            "tickets.issued projection into Ticketing",
        )
        ticket_id, ticket_code = ticket
        client.wait_notification_sent("tickets_issued")

        buyer_token = ticket_link_token(ticket_id, "test-ticket-link-secret")
        ticket_html = client.request(
            "ticketing",
            "GET",
            f"/api/v1/ticketing/tickets/{ticket_id}?token={buyer_token}",
        )
        assert ticket_html.status == 200, ticket_html.text
        assert "text/html" in (ticket_html.header("Content-Type") or "")
        assert ticket_code in ticket_html.text
        assert "&lt;script&gt;alert(1)&lt;/script&gt;" in ticket_html.text
        assert "<script>alert(1)</script>" not in ticket_html.text

        first_scan = client.request(
            "ticketing",
            "POST",
            "/api/v1/ticketing/check-in",
            {"code": ticket_code, "event_id": event["event_id"]},
            token=staff["token"],
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert first_scan.status == 200, first_scan.text
        assert first_scan.json["status"] == "admitted"
        assert first_scan.json.get("scanned_at")

        second_scan = client.request(
            "ticketing",
            "POST",
            "/api/v1/ticketing/check-in",
            {"code": ticket_code, "event_id": event["event_id"]},
            token=staff["token"],
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert second_scan.status == 200, second_scan.text
        assert second_scan.json["status"] == "already_used"
        assert second_scan.json.get("scanned_at") == first_scan.json["scanned_at"]

        captured = _collect_events(
            stack,
            capture_queue,
            {"event.published", "message.requested", "order.paid", "tickets.issued"},
        )
        for message in captured:
            validate_event_message(message)

        guest_otp_messages = [
            message
            for message in captured
            if message["event_type"] == "message.requested"
            and message["data"]["template"] == "guest_otp"
        ]
        assert guest_otp_messages and guest_otp_messages[-1].get("request_id") == otp_request_id

        published_messages = [
            message
            for message in captured
            if message["event_type"] == "event.published"
            and message["data"]["event_id"] == event["event_id"]
        ]
        assert published_messages and published_messages[0].get("request_id") == publish_request_id

        order_paid_messages = [
            message
            for message in captured
            if message["event_type"] == "order.paid"
            and message["data"]["order_id"] == order_id
        ]
        assert order_paid_messages and order_paid_messages[0].get("request_id") == checkout_request_id

        tickets_issued_messages = [
            message
            for message in captured
            if message["event_type"] == "tickets.issued"
            and message["data"]["order_id"] == order_id
        ]
        assert tickets_issued_messages
        assert tickets_issued_messages[0].get("request_id") == checkout_request_id
    finally:
        stack.rabbit.delete_queue(capture_queue)


def _ticket_row(order_id: str) -> tuple[str, str] | None:
    rows = psql(
        "SELECT ticket_id::text || '|' || code FROM ticketing.tickets WHERE order_id = "
        f"{sql_literal(order_id)}::uuid ORDER BY created_at LIMIT 1"
    )
    if not rows:
        return None
    ticket_id, code = rows.split("|", 1)
    return ticket_id, code


def test_notifications_delivery_status_contract_shape(clean_stack) -> None:
    client = clean_stack.client
    phone = unique_phone()
    client.guest_token(phone)
    client.wait_notification_sent("guest_otp")
    delivery_id = psql(
        "SELECT id::text FROM notifications.deliveries WHERE template = 'guest_otp' ORDER BY created_at DESC LIMIT 1"
    )
    response = client.request("notifications", "GET", f"/api/v1/notifications/deliveries/{delivery_id}")
    assert response.status == 200, response.text
    body = response.json
    for key in (
        "id",
        "channel",
        "status",
        "attempts",
        "bounced",
        "recipient_redacted",
        "created_at",
        "updated_at",
    ):
        assert key in body, f"missing {key}: {body}"
    assert body["channel"] == "sms"
    assert body["status"] == "sent"
    assert body["bounced"] is False
    assert phone not in body["recipient_redacted"]
