"""Create local fixtures for the load test scenarios."""

from __future__ import annotations

import sys
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from tests.harness import NotificationStack, unique_email, unique_phone  # noqa: E402


def prepare_booking_fixture(
    client: NotificationStack,
    total_buyers: int = 500,
    seats_available: int = 50,
) -> dict[str, Any]:
    setup = client.setup_published_event(
        event_name="Load Booking 500",
        price_cents=0,
        capacity=seats_available,
    )
    event = setup["event"]
    phones = [f"+2547{10000000 + index:08d}" for index in range(total_buyers)]
    tokens = client.guest_tokens(phones)
    return {
        "event_id": event["event_id"],
        "ticket_type_id": event["ticket_type_id"],
        "auth_tokens": tokens,
    }


def prepare_ticketing_fixture(client: NotificationStack) -> dict[str, Any]:
    setup = client.setup_published_event(
        event_name="Load Ticketing 20",
        price_cents=0,
        capacity=5,
    )
    event = setup["event"]
    guest_token = client.guest_token(unique_phone())
    purchase = client.hold_and_checkout(
        guest_token,
        event,
        email=unique_email("load-ticket"),
    )
    order_id = purchase["order"]["id"]
    _, ticket_code = client.wait_ticket(order_id)
    return {
        "event_id": event["event_id"],
        "ticket_code": ticket_code,
        "staff_token": setup["staff"]["token"],
    }
