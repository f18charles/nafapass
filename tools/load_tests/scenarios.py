"""Pre-built load test scenarios for concurrency verification.

Usage:
    python -m load_tests --scenario booking500 --base-url http://localhost:8080
    python -m load_tests --scenario ticket20  --base-url http://localhost:8080
    python -m load_tests --scenario notif_storm --base-url http://localhost:8080
"""

import time
import uuid
from typing import List, Tuple

from load_tests.harness import http_post, run_scenario, ScenarioResult


# ---------------------------------------------------------------------------
# Scenario: Booking — 500 parallel buyers competing for 50 seats
# ---------------------------------------------------------------------------

def scenario_booking_500_for_50(
    base_url: str,
    event_id: str,
    ticket_type_id: str,
    total_buyers: int = 500,
    seats_available: int = 50,
) -> ScenarioResult:
    """
    500 parallel buyers place holds for 1 seat each.
    Exactly `seats_available` should succeed (201); the rest get 409 (sold out)
    or 400/503 (limit exceeded / Redis down).

    This verifies the "no overselling" invariant from the design document.
    """
    counter_lock = __import__("threading").Lock()
    hold_success_count = [0]

    def worker(i: int) -> Tuple[bool, str, float]:
        payload = {
            "event_id": event_id,
            "items": [{"ticket_type_id": ticket_type_id, "quantity": 1}],
        }
        start = time.time()
        status, body = http_post(
            f"{base_url}/api/v1/booking/holds",
            payload,
            headers={"X-Request-Id": str(uuid.uuid4())},
        )
        latency_ms = (time.time() - start) * 1000.0

        if status == 201:
            with counter_lock:
                hold_success_count[0] += 1
            return (True, None, latency_ms)
        else:
            code = body.get("code", f"http_{status}")
            return (False, code, latency_ms)

    result = run_scenario(
        name="booking_500_for_50",
        base_url=base_url,
        worker_fn=worker,
        total_requests=total_buyers,
        concurrency=min(50, total_buyers),
    )

    # Assertion: exactly seats_available holds should succeed
    actual = hold_success_count[0]
    if actual == seats_available:
        result.assertions_passed = True
        result.assertion_messages.append(
            f"PASS: Exactly {seats_available} of {total_buyers} buyers got holds"
        )
    else:
        result.assertions_passed = False
        result.assertion_messages.append(
            f"FAIL: Expected {seats_available} successful holds, got {actual}. "
            f"Overselling or under-selling detected."
        )

    return result


# ---------------------------------------------------------------------------
# Scenario: Ticketing — 20 gates scanning the same code simultaneously
# ---------------------------------------------------------------------------

def scenario_ticketing_20_gates(
    base_url: str,
    event_id: str,
    ticket_code: str,
    num_gates: int = 20,
) -> ScenarioResult:
    """
    20 gate staff scan the same ticket code at the same time.
    Exactly 1 should get status "admitted"; the rest get "already_used".

    This verifies the "single entry" invariant from ADR 013.
    """
    admitted_count = [0]
    lock = __import__("threading").Lock()

    def worker(i: int) -> Tuple[bool, str, float]:
        payload = {"code": ticket_code, "event_id": event_id}
        start = time.time()
        status, body = http_post(
            f"{base_url}/api/v1/ticketing/check-in",
            payload,
            headers={"X-Request-Id": str(uuid.uuid4()), "Idempotency-Key": str(uuid.uuid4())},
        )
        latency_ms = (time.time() - start) * 1000.0

        if status == 200:
            result_status = body.get("status", "")
            if result_status == "admitted":
                with lock:
                    admitted_count[0] += 1
                return (True, None, latency_ms)
            else:
                return (False, result_status, latency_ms)
        else:
            code = body.get("code", f"http_{status}")
            return (False, code, latency_ms)

    result = run_scenario(
        name="ticketing_20_gates",
        base_url=base_url,
        worker_fn=worker,
        total_requests=num_gates,
        concurrency=num_gates,
    )

    actual = admitted_count[0]
    if actual == 1:
        result.assertions_passed = True
        result.assertion_messages.append(
            f"PASS: Exactly 1 of {num_gates} gates admitted the ticket"
        )
    else:
        result.assertions_passed = False
        result.assertion_messages.append(
            f"FAIL: Expected 1 admission, got {actual}. "
            f"Double-entry violation detected."
        )

    return result


# ---------------------------------------------------------------------------
# Scenario: Notifications — cancellation storm alongside priority OTPs
# ---------------------------------------------------------------------------

def scenario_notifications_storm(
    base_url: str,
    num_cancellations: int = 1000,
    num_otps: int = 50,
) -> ScenarioResult:
    """
    Fire `num_cancellations` cancellation notices at the Notifications service
    simultaneously with `num_otps` high-priority OTP codes.
    Asserts that OTPs are delivered within a tighter latency budget than
    bulk cancellations (priority queue verification).
    """
    otp_latencies: List[float] = []
    cancel_latencies: List[float] = []
    lock = __import__("threading").Lock()

    def worker(i: int) -> Tuple[bool, str, float]:
        is_otp = i < num_otps
        if is_otp:
            payload = {
                "event_id": "otp-test-event",
                "channel": "sms",
                "template": "otp_code",
                "priority": "high",
            }
        else:
            payload = {
                "event_id": f"cancelled-event-{i % 10}",
                "channel": "email",
                "template": "event_cancelled",
                "priority": "normal",
            }

        start = time.time()
        status, body = http_post(
            f"{base_url}/api/v1/notifications/request",
            payload,
            headers={"X-Request-Id": str(uuid.uuid4())},
        )
        latency_ms = (time.time() - start) * 1000.0

        if status in (200, 202):
            with lock:
                if is_otp:
                    otp_latencies.append(latency_ms)
                else:
                    cancel_latencies.append(latency_ms)
            return (True, None, latency_ms)
        else:
            code = body.get("code", f"http_{status}")
            return (False, code, latency_ms)

    total = num_otps + num_cancellations
    result = run_scenario(
        name="notifications_storm",
        base_url=base_url,
        worker_fn=worker,
        total_requests=total,
        concurrency=min(100, total),
    )

    # Assertion: OTP p99 should be lower than cancellation p99 (priority works)
    if otp_latencies and cancel_latencies:
        otp_p99 = sorted(otp_latencies)[min(int(len(otp_latencies) * 0.99), len(otp_latencies) - 1)]
        cancel_p99 = sorted(cancel_latencies)[min(int(len(cancel_latencies) * 0.99), len(cancel_latencies) - 1)]
        if otp_p99 < cancel_p99:
            result.assertions_passed = True
            result.assertion_messages.append(
                f"PASS: OTP p99 ({otp_p99:.1f}ms) < cancellation p99 ({cancel_p99:.1f}ms)"
            )
        else:
            result.assertions_passed = False
            result.assertion_messages.append(
                f"FAIL: OTP p99 ({otp_p99:.1f}ms) >= cancellation p99 ({cancel_p99:.1f}ms). "
                f"Priority queue may not be working."
            )
    else:
        result.assertions_passed = False
        result.assertion_messages.append("FAIL: No latency data collected (all requests failed?)")

    return result


# ---------------------------------------------------------------------------
# Scenario registry
# ---------------------------------------------------------------------------

SCENARIOS = {
    "booking500": scenario_booking_500_for_50,
    "ticket20": scenario_ticketing_20_gates,
    "notif_storm": scenario_notifications_storm,
}


def run_all(base_url: str, scenario: str = "all") -> List[ScenarioResult]:
    """Run one or all scenarios and return results."""
    results: List[ScenarioResult] = []

    if scenario in ("all", "booking500"):
        results.append(
            scenario_booking_500_for_50(
                base_url,
                event_id="00000000-0000-0000-0000-000000000001",
                ticket_type_id="00000000-0000-0000-0000-000000000002",
            )
        )

    if scenario in ("all", "ticket20"):
        results.append(
            scenario_ticketing_20_gates(
                base_url,
                event_id="00000000-0000-0000-0000-000000000001",
                ticket_code="ABCDEFGH1234",
            )
        )

    if scenario in ("all", "notif_storm"):
        results.append(
            scenario_notifications_storm(base_url)
        )

    return results
