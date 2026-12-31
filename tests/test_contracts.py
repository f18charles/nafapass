from __future__ import annotations

import uuid

from tests.harness import assert_error_envelope, http_request, uuid_value
from tests.schema import validate_event_message

SERVICE_PREFIXES = {
    "identity": "/api/v1/identity",
    "events": "/api/v1/events",
    "booking": "/api/v1/booking",
    "billing": "/api/v1/billing",
    "ticketing": "/api/v1/ticketing",
    "notifications": "/api/v1/notifications",
}


def test_health_metrics_and_request_id_contract_for_all_services(clean_stack) -> None:
    client = clean_stack.client
    for service, prefix in SERVICE_PREFIXES.items():
        for path in (
            "/health/live",
            f"{prefix}/health/live",
            "/health/ready",
            f"{prefix}/health/ready",
        ):
            response = client.request(service, "GET", path)
            assert response.status == 200, f"{service} {path}: {response.status} {response.text}"
            assert response.json.get("status") in {"ok", "ready"}, f"{service} {path}: {response.text}"
            uuid.UUID(response.header("X-Request-Id"))
        for path in ("/metrics", f"{prefix}/metrics"):
            response = client.request(service, "GET", path)
            assert response.status == 200, f"{service} {path}: {response.status}"
            for metric in ("http_requests_total", "http_request_duration_seconds"):
                assert metric in response.text, f"{service} {path} missing {metric}"

    fake = http_request("GET", clean_stack.urls["fake"] + "/health")
    assert fake.status == 200 and fake.json.get("status") == "ok"


def test_error_envelope_and_request_id_contract_for_all_services(clean_stack) -> None:
    client = clean_stack.client
    cases = [
        ("identity", "GET", "/api/v1/identity/organisations", None),
        ("events", "POST", "/api/v1/events/events", {}),
        ("booking", "POST", "/api/v1/booking/holds", {}),
        ("billing", "POST", "/api/v1/billing/payments", {}),
        ("ticketing", "POST", "/api/v1/ticketing/check-in", {}),
        ("notifications", "GET", "/api/v1/notifications/deliveries/not-a-uuid", None),
    ]
    for service, method, path, body in cases:
        request_id = uuid_value()
        response = client.request(service, method, path, body, request_id=request_id)
        assert response.status >= 400, f"{service} {path} unexpectedly succeeded: {response.status}"
        assert response.header("X-Request-Id") == request_id
        assert_error_envelope(response, expected_code_prefix=f"{service}.")
        assert response.json["request_id"] == request_id

    # Missing request id is generated and returned in header and error payload.
    generated = http_request(
        "GET",
        clean_stack.urls["notifications"] + "/api/v1/notifications/deliveries/not-a-uuid",
    )
    assert generated.status == 400
    header_id = generated.header("X-Request-Id")
    assert header_id
    uuid.UUID(header_id)
    assert generated.json["request_id"] == header_id


def test_rpc_json_contracts_match_proto_fields(clean_stack) -> None:
    client = clean_stack.client
    request_id = uuid_value()

    capacity = client.request(
        "booking",
        "POST",
        "/internal/rpc/capacity-check",
        {
            "event_id": uuid_value(),
            "ticket_type_id": uuid_value(),
            "proposed_capacity": 10,
            "request_id": request_id,
        },
    )
    assert capacity.status == 200, capacity.text
    assert isinstance(capacity.json["allowed"], bool)
    assert isinstance(capacity.json["current_sold"], int)
    assert isinstance(capacity.json["current_held"], int)
    assert isinstance(capacity.json["message"], str)

    organiser = client.request(
        "identity",
        "POST",
        "/internal/rpc/check-organiser-approval",
        {"org_id": uuid_value(), "request_id": request_id},
    )
    assert organiser.status == 200, organiser.text
    assert organiser.json == {"approved": False, "active_member": False, "role": ""}

    staff = client.request(
        "identity",
        "POST",
        "/internal/rpc/verify-staff",
        {"user_id": uuid_value(), "org_id": uuid_value(), "request_id": request_id},
    )
    assert staff.status == 200, staff.text
    assert staff.json == {"verified": False, "active_member": False, "role": ""}

    deposit = client.request(
        "billing",
        "POST",
        "/internal/rpc/check-deposit-cleared",
        {"event_id": uuid_value(), "request_id": request_id},
    )
    assert deposit.status == 200, deposit.text
    assert deposit.json == {"cleared": False, "state": "due"}


def test_public_prefixed_internal_rpc_aliases_are_gone(clean_stack) -> None:
    client = clean_stack.client
    cases = [
        ("identity", "POST", "/api/v1/identity/internal/rpc/verify-staff", {}),
        ("identity", "POST", "/api/v1/identity/internal/rpc/check-organiser-approval", {}),
        ("booking", "POST", "/api/v1/booking/internal/rpc/capacity-check", {}),
        ("billing", "POST", "/api/v1/billing/internal/rpc/check-deposit-cleared", {}),
    ]
    for service, method, path, body in cases:
        response = client.request(service, method, path, body)
        assert response.status in {401, 404}, f"{service} {path} returned {response.status}"


def test_event_schema_validator_rejects_bad_envelopes() -> None:
    good = {
        "message_id": uuid_value(),
        "event_type": "event.completed",
        "version": 1,
        "occurred_at": "2026-12-31T12:00:00Z",
        "aggregate_id": uuid_value(),
        "data": {"event_id": uuid_value()},
    }
    validate_event_message(good)
    bad = dict(good)
    bad.pop("message_id")
    try:
        validate_event_message(bad)
    except AssertionError as error:
        assert "missing required property 'message_id'" in str(error)
    else:
        raise AssertionError("validator accepted an invalid envelope")
