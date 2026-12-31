"""Pre-built load test scenarios for concurrency verification.

Usage:
    python -m load_tests --scenario booking500
    python -m load_tests --scenario ticket20
    python -m load_tests --scenario notif_storm
"""

from __future__ import annotations

import base64
import json
import subprocess
import time
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any, List, Optional, Tuple

from load_tests.harness import ScenarioResult, http_post, run_scenario


# ---------------------------------------------------------------------------
# Scenario: Booking — 500 parallel buyers competing for 50 seats
# ---------------------------------------------------------------------------

def scenario_booking_500_for_50(
    base_url: str,
    event_id: str,
    ticket_type_id: str,
    auth_tokens: Optional[List[str]] = None,
    total_buyers: int = 500,
    seats_available: int = 50,
) -> ScenarioResult:
    """500 parallel buyers place holds for 1 seat each using unique guest tokens."""
    counter_lock = __import__("threading").Lock()
    hold_success_count = [0]
    if auth_tokens is not None and len(auth_tokens) < total_buyers:
        raise ValueError(f"need {total_buyers} auth tokens, got {len(auth_tokens)}")

    def worker(i: int) -> Tuple[bool, str, float]:
        payload = {
            "event_id": event_id,
            "items": [{"ticket_type_id": ticket_type_id, "quantity": 1}],
        }
        headers = {"X-Request-Id": str(uuid.uuid4())}
        if auth_tokens is not None:
            headers["Authorization"] = f"Bearer {auth_tokens[i]}"
        start = time.time()
        status, body = http_post(f"{base_url}/api/v1/booking/holds", payload, headers=headers)
        latency_ms = (time.time() - start) * 1000.0

        if status == 201:
            with counter_lock:
                hold_success_count[0] += 1
            return (True, None, latency_ms)
        code = body.get("code", f"http_{status}") if isinstance(body, dict) else f"http_{status}"
        return (False, code, latency_ms)

    result = run_scenario(
        name="booking_500_for_50",
        base_url=base_url,
        worker_fn=worker,
        total_requests=total_buyers,
        concurrency=min(50, total_buyers),
    )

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
            "Overselling or under-selling detected."
        )
    return result


# ---------------------------------------------------------------------------
# Scenario: Ticketing — 20 gates scanning the same code simultaneously
# ---------------------------------------------------------------------------

def scenario_ticketing_20_gates(
    base_url: str,
    event_id: str,
    ticket_code: str,
    staff_token: Optional[str] = None,
    num_gates: int = 20,
) -> ScenarioResult:
    """20 gate staff scan the same ticket code; exactly 1 admission."""
    admitted_count = [0]
    lock = __import__("threading").Lock()

    def worker(_i: int) -> Tuple[bool, str, float]:
        payload = {"code": ticket_code, "event_id": event_id}
        headers = {
            "X-Request-Id": str(uuid.uuid4()),
            "Idempotency-Key": str(uuid.uuid4()),
        }
        if staff_token:
            headers["Authorization"] = f"Bearer {staff_token}"
        start = time.time()
        status, body = http_post(f"{base_url}/api/v1/ticketing/check-in", payload, headers=headers)
        latency_ms = (time.time() - start) * 1000.0

        if status == 200:
            result_status = body.get("status", "") if isinstance(body, dict) else ""
            if result_status == "admitted":
                with lock:
                    admitted_count[0] += 1
                return (True, None, latency_ms)
            return (False, result_status, latency_ms)
        code = body.get("code", f"http_{status}") if isinstance(body, dict) else f"http_{status}"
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
            f"FAIL: Expected 1 admission, got {actual}. Double-entry violation detected."
        )
    return result


# ---------------------------------------------------------------------------
# Scenario: Notifications — cancellation storm alongside priority OTPs
# ---------------------------------------------------------------------------

def _psql(sql: str) -> str:
    result = subprocess.run(
        [
            "docker",
            "exec",
            "-i",
            "-e",
            "PGPASSWORD=postgres",
            "nafapass-postgres",
            "psql",
            "-U",
            "postgres",
            "-d",
            "nafapass",
            "-tA",
            "-v",
            "ON_ERROR_STOP=1",
            "-c",
            sql,
        ],
        check=True,
        capture_output=True,
        text=True,
    )
    return result.stdout.strip()


def _rabbit_publish(exchange: str, routing_key: str, payload: dict[str, Any]) -> None:
    auth = base64.b64encode(b"guest:guest").decode()
    url = (
        f"http://127.0.0.1:15672/api/exchanges/%2f/"
        f"{urllib.parse.quote(exchange, safe='')}/publish"
    )
    request = urllib.request.Request(
        url,
        data=json.dumps(
            {
                "properties": {},
                "routing_key": routing_key,
                "payload": json.dumps(payload),
                "payload_encoding": "string",
            }
        ).encode(),
        headers={"Content-Type": "application/json", "Authorization": f"Basic {auth}"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=10) as response:
        response.read()


def _percentile(values: List[float], fraction: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    index = min(int(len(ordered) * fraction), len(ordered) - 1)
    return ordered[index]


def scenario_notifications_storm(
    num_cancellations: int = 1000,
    num_otps: int = 50,
    timeout_seconds: float = 180.0,
) -> ScenarioResult:
    """Publish a cancellation burst beside priority OTPs and compare delivery latency."""
    started = time.time()
    start_iso = datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    events_count = 10
    per_event = max(1, num_cancellations // events_count)
    bulk_count = events_count * per_event
    event_ids = [str(uuid.uuid4()) for _ in range(events_count)]
    for event_id in event_ids:
        _psql(
            "INSERT INTO notifications.recipient_links "
            "(order_id, event_id, email, phone, updated_at) "
            "SELECT gen_random_uuid(), "
            f"'{event_id}'::uuid, 'load-' || gen_random_uuid() || '@example.com', '', now() "
            f"FROM generate_series(1, {per_event})"
        )
    expires_at = (datetime.now(timezone.utc) + timedelta(minutes=5)).strftime("%Y-%m-%dT%H:%M:%SZ")
    for event_id in event_ids:
        _rabbit_publish(
            ".events",
            "event.cancelled",
            {
                "message_id": str(uuid.uuid4()),
                "event_type": "event.cancelled",
                "version": 1,
                "occurred_at": start_iso,
                "aggregate_id": event_id,
                "aggregate_version": 1,
                "data": {"event_id": event_id, "reason": "load test cancellation storm"},
            },
        )
    for i in range(num_otps):
        phone = f"+2547{20000000 + i:08d}"
        _rabbit_publish(
            ".events",
            "message.requested",
            {
                "message_id": str(uuid.uuid4()),
                "event_type": "message.requested",
                "version": 1,
                "occurred_at": start_iso,
                "aggregate_id": str(uuid.uuid4()),
                "aggregate_version": 1,
                "data": {
                    "recipient": phone,
                    "channel": "sms",
                    "template": "guest_otp",
                    "payload": {"code": f"{100000 + i:06d}"},
                    "expires_at": expires_at,
                },
            },
        )

    deadline = time.time() + timeout_seconds
    expected_bulk = bulk_count
    otp_latencies: List[float] = []
    bulk_latencies: List[float] = []
    while time.time() < deadline:
        rows = _psql(
            "SELECT template || '|' || "
            "COALESCE((EXTRACT(EPOCH FROM (sent_at - created_at)) * 1000)::text, '') "
            "FROM notifications.deliveries "
            f"WHERE created_at >= '{start_iso}'::timestamptz "
            "AND template IN ('guest_otp', 'event_cancelled') AND status = 'sent'"
        )
        otp_latencies = []
        bulk_latencies = []
        for line in rows.splitlines():
            if not line:
                continue
            template, latency = line.split("|", 1)
            if latency:
                value = float(latency)
                if template == "guest_otp":
                    otp_latencies.append(value)
                else:
                    bulk_latencies.append(value)
        if len(otp_latencies) >= num_otps and len(bulk_latencies) >= expected_bulk:
            break
        time.sleep(0.5)

    duration = time.time() - started
    total = num_otps + expected_bulk
    sent = len(otp_latencies) + len(bulk_latencies)
    all_latencies = otp_latencies + bulk_latencies
    result = ScenarioResult(
        name="notifications_storm",
        total_requests=total,
        success_count=sent,
        failure_count=total - sent,
        error_distribution={} if sent == total else {"not_delivered": total - sent},
        latency_ms_p50=_percentile(all_latencies, 0.50),
        latency_ms_p90=_percentile(all_latencies, 0.90),
        latency_ms_p99=_percentile(all_latencies, 0.99),
        latency_ms_min=min(all_latencies) if all_latencies else 0.0,
        latency_ms_max=max(all_latencies) if all_latencies else 0.0,
        duration_seconds=duration,
    )
    if sent != total:
        result.assertions_passed = False
        result.assertion_messages.append(
            f"FAIL: only {len(otp_latencies)}/{num_otps} OTP and "
            f"{len(bulk_latencies)}/{expected_bulk} bulk deliveries were sent"
        )
    elif otp_latencies and bulk_latencies:
        otp_p99 = _percentile(otp_latencies, 0.99)
        bulk_p99 = _percentile(bulk_latencies, 0.99)
        if otp_p99 < bulk_p99:
            result.assertions_passed = True
            result.assertion_messages.append(
                f"PASS: OTP p99 ({otp_p99:.1f}ms) < cancellation p99 ({bulk_p99:.1f}ms)"
            )
        else:
            result.assertions_passed = False
            result.assertion_messages.append(
                f"FAIL: OTP p99 ({otp_p99:.1f}ms) >= cancellation p99 ({bulk_p99:.1f}ms)."
            )
    else:
        result.assertions_passed = False
        result.assertion_messages.append("FAIL: no latency data collected")
    return result


SCENARIOS = {
    "booking500": scenario_booking_500_for_50,
    "ticket20": scenario_ticketing_20_gates,
    "notif_storm": scenario_notifications_storm,
}
