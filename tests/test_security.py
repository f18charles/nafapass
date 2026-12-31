from __future__ import annotations

import uuid

from tests.harness import psql, sql_literal, unique_email, unique_phone, uuid_value


def test_guest_national_id_limit_and_encrypted_holder_id(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    setup = client.setup_published_event(
        event_name="ID Limit Security",
        price_cents=0,
        capacity=2,
    )
    event = setup["event"]
    national_id = f"ID-SAME-{uuid.uuid4().hex[:8]}"
    token_a = client.guest_token(unique_phone(), national_id=national_id)
    token_b = client.guest_token(unique_phone(), national_id=national_id)

    hold_a = client.request(
        "booking",
        "POST",
        "/api/v1/booking/holds",
        {
            "event_id": event["event_id"],
            "items": [{"ticket_type_id": event["ticket_type_id"], "quantity": 1}],
        },
        token=token_a,
    )
    assert hold_a.status == 201, hold_a.text
    hold_b = client.request(
        "booking",
        "POST",
        "/api/v1/booking/holds",
        {
            "event_id": event["event_id"],
            "items": [{"ticket_type_id": event["ticket_type_id"], "quantity": 1}],
        },
        token=token_b,
    )
    assert hold_b.status == 409, hold_b.text
    assert hold_b.json["code"] == "booking.hold_limit_reached"

    checkout = client.request(
        "booking",
        "POST",
        "/api/v1/booking/checkout",
        {
            "hold_token": hold_a.json["hold_token"],
            "guest": {"email": unique_email("id-owner")},
        },
        token=token_a,
        headers={"Idempotency-Key": str(uuid.uuid4())},
    )
    assert checkout.status == 201, checkout.text
    order_id = checkout.json["id"]
    row = psql(
        "SELECT octet_length(holder_id_encrypted) || '|' || octet_length(holder_id_hash) "
        "|| '|' || encode(holder_id_encrypted, 'hex') FROM booking.orders WHERE id = "
        f"{sql_literal(order_id)}::uuid"
    )
    encrypted_len, hash_len, encrypted_hex = row.split("|", 2)
    assert int(encrypted_len) > 0
    assert int(hash_len) == 32
    assert national_id.encode().hex() not in encrypted_hex
    old_column = psql(
        "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'booking' "
        "AND table_name = 'orders' AND column_name = 'holder_id'"
    )
    assert old_column == "0"


def test_billing_sensitive_routes_require_auth(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    admin_token, _ = client.create_admin(unique_email("admin"))
    organiser = client.create_organiser(admin_token, "Security Billing Org")

    refund_body = {"order_id": uuid_value(), "reason": "admin"}
    no_token_refund = client.request(
        "billing",
        "POST",
        "/api/v1/billing/refunds",
        refund_body,
        headers={"Idempotency-Key": str(uuid.uuid4())},
    )
    assert no_token_refund.status == 401, no_token_refund.text
    non_admin_refund = client.request(
        "billing",
        "POST",
        "/api/v1/billing/refunds",
        refund_body,
        token=organiser["token"],
        headers={"Idempotency-Key": str(uuid.uuid4())},
    )
    assert non_admin_refund.status == 403, non_admin_refund.text

    assert client.request(
        "billing",
        "POST",
        "/api/v1/billing/payments",
        {
            "order_id": uuid_value(),
            "amount_cents": 10000,
            "currency_code": "KES",
            "provider": "fake",
        },
        headers={"Idempotency-Key": str(uuid.uuid4())},
    ).status == 401
    assert client.request(
        "billing",
        "GET",
        f"/api/v1/billing/deposits?event_id={uuid_value()}",
    ).status == 401
    assert client.request(
        "billing",
        "GET",
        f"/api/v1/billing/invoices/{uuid_value()}",
    ).status == 401
