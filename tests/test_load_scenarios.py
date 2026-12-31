from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools"
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

from load_tests.fixtures import prepare_booking_fixture, prepare_ticketing_fixture  # noqa: E402
from load_tests.scenarios import (  # noqa: E402
    scenario_booking_500_for_50,
    scenario_notifications_storm,
    scenario_ticketing_20_gates,
)


def test_booking_500_buyers_for_50_seats(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    fixture = prepare_booking_fixture(client)
    result = scenario_booking_500_for_50(
        stack.urls["booking"],
        fixture["event_id"],
        fixture["ticket_type_id"],
        auth_tokens=fixture["auth_tokens"],
    )
    assert result.assertions_passed, result.assertion_messages
    assert result.success_count == 50, result.error_distribution


def test_ticketing_20_gates_single_admission(clean_stack) -> None:
    stack = clean_stack
    client = stack.client
    fixture = prepare_ticketing_fixture(client)
    result = scenario_ticketing_20_gates(
        stack.urls["ticketing"],
        fixture["event_id"],
        fixture["ticket_code"],
        staff_token=fixture["staff_token"],
    )
    assert result.assertions_passed, result.assertion_messages
    assert result.success_count == 1


def test_notifications_storm_keeps_priority_otps_fast(clean_stack) -> None:
    result = scenario_notifications_storm(
        num_cancellations=1000,
        num_otps=50,
        timeout_seconds=90,
    )
    assert result.assertions_passed, result.assertion_messages
    assert result.success_count == result.total_requests
