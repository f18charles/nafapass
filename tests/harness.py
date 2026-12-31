"""HTTP, PostgreSQL, Redis, and RabbitMQ helpers for E2E tests."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import subprocess
import time
from datetime import datetime, timedelta, timezone
import urllib.error
import urllib.parse
import urllib.request
import uuid
from dataclasses import dataclass
from typing import Any, Callable

RABBIT_MANAGEMENT = "http://127.0.0.1:15672/api"
RABBIT_AUTH = base64.b64encode(b"guest:guest").decode()
POSTGRES_CONTAINER = "nafapass-postgres"
REDIS_CONTAINER = "nafapass-redis"


@dataclass
class Response:
    status: int
    headers: dict[str, str]
    text: str
    body: Any

    @property
    def json(self) -> Any:
        return self.body

    def header(self, name: str) -> str | None:
        wanted = name.lower()
        for key, value in self.headers.items():
            if key.lower() == wanted:
                return value
        return None


def _json_or_text(raw: str) -> Any:
    if not raw:
        return {}
    try:
        return json.loads(raw)
    except json.JSONDecodeError:
        return raw


def http_request(
    method: str,
    url: str,
    body: Any = None,
    token: str | None = None,
    headers: dict[str, str] | None = None,
    timeout: float = 15.0,
) -> Response:
    data = None
    request_headers = {"Accept": "*/*", **(headers or {})}
    if body is not None:
        data = json.dumps(body).encode()
        request_headers.setdefault("Content-Type", "application/json")
    if token is not None:
        request_headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, data=data, headers=request_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode()
            return Response(resp.status, dict(resp.headers.items()), raw, _json_or_text(raw))
    except urllib.error.HTTPError as error:
        raw = error.read().decode()
        return Response(error.code, dict(error.headers.items()), raw, _json_or_text(raw))
    except (urllib.error.URLError, TimeoutError, OSError) as error:
        return Response(0, {}, str(error), {})


def rabbit_request(method: str, path: str, body: Any = None) -> Any:
    headers = {"Authorization": f"Basic {RABBIT_AUTH}"}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(
        f"{RABBIT_MANAGEMENT}{path}", data=data, headers=headers, method=method
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        raw = resp.read().decode()
        return _json_or_text(raw)


class RabbitAdmin:
    def __init__(self) -> None:
        self._vhost = "%2f"

    @staticmethod
    def _queue_path(name: str) -> str:
        return f"/queues/%2f/{urllib.parse.quote(name, safe='')}"

    def ensure_queue(self, name: str) -> None:
        rabbit_request("PUT", self._queue_path(name), {"durable": True, "auto_delete": False, "arguments": {}})

    def bind(self, exchange: str, queue: str, routing_key: str) -> None:
        path = (
            f"/bindings/%2f/e/{urllib.parse.quote(exchange, safe='')}"
            f"/q/{urllib.parse.quote(queue, safe='')}"
        )
        rabbit_request("POST", path, {"routing_key": routing_key, "arguments": {}})

    def purge(self, name: str) -> None:
        rabbit_request("DELETE", f"{self._queue_path(name)}/contents")

    def delete_queue(self, name: str) -> None:
        rabbit_request("DELETE", self._queue_path(name))

    def create_capture(self, name: str, exchange: str = ".events") -> None:
        self.ensure_queue(name)
        self.bind(exchange, name, "#")

    def messages(self, queue: str, count: int = 200) -> list[dict[str, Any]]:
        rows = rabbit_request(
            "POST",
            f"{self._queue_path(queue)}/get",
            {"count": count, "ackmode": "ack_requeue_false", "encoding": "auto"},
        )
        out: list[dict[str, Any]] = []
        for row in rows or []:
            payload = row.get("payload")
            if isinstance(payload, str):
                out.append(json.loads(payload))
        return out

    def purge_known(self) -> None:
        for queue in (
            "booking.inbox",
            "ticketing.inbox",
            "billing.events",
            "notifications.priority",
            "notifications.bulk",
            "notifications.dlq",
        ):
            try:
                self.purge(queue)
            except urllib.error.HTTPError as error:
                if error.code != 404:
                    raise


def psql(sql: str) -> str:
    result = subprocess.run(
        [
            "docker",
            "exec",
            "-i",
            "-e",
            "PGPASSWORD=postgres",
            POSTGRES_CONTAINER,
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


def redis_cli(*args: str) -> str:
    result = subprocess.run(
        ["docker", "exec", REDIS_CONTAINER, "redis-cli", *args],
        check=True,
        capture_output=True,
        text=True,
    )
    return result.stdout.strip()


def redis_flushall() -> None:
    redis_cli("FLUSHALL")


def sql_literal(value: str) -> str:
    return "'" + value.replace("'", "''") + "'"


def wait_until(predicate: Callable[[], Any], description: str, timeout: float = 20.0, interval: float = 0.2) -> Any:
    deadline = time.monotonic() + timeout
    last_error: Exception | None = None
    while time.monotonic() < deadline:
        try:
            result = predicate()
            if result:
                return result
        except Exception as error:  # noqa: BLE001 - diagnostic wrapper for polling
            last_error = error
        time.sleep(interval)
    detail = f": {last_error}" if last_error else ""
    raise AssertionError(f"timed out waiting for {description}{detail}")


def unique_suffix() -> str:
    return uuid.uuid4().hex[:10]


def unique_email(prefix: str = "user") -> str:
    return f"{prefix}-{unique_suffix()}@example.com"


def unique_phone() -> str:
    digits = int(uuid.uuid4().int % 10**8)
    return f"+2547{digits:08d}"


def uuid_value() -> str:
    return str(uuid.uuid4())


def ticket_link_token(ticket_id: str, secret: str) -> str:
    return hmac.new(secret.encode(), ticket_id.encode(), hashlib.sha256).hexdigest()


def assert_error_envelope(response: Response, expected_code_prefix: str | None = None) -> None:
    assert isinstance(response.body, dict), f"error body is not JSON: {response.text}"
    for key in ("code", "message", "request_id"):
        assert key in response.body, f"missing {key} in error envelope: {response.body}"
    assert isinstance(response.body["code"], str) and response.body["code"]
    assert isinstance(response.body["message"], str)
    uuid.UUID(response.body["request_id"])
    if expected_code_prefix:
        assert response.body["code"].startswith(expected_code_prefix), response.body["code"]


class NotificationStack:
    """Live local stack client and domain helpers."""

    def __init__(
        self,
        urls: dict[str, str],
        rabbit: RabbitAdmin,
    ) -> None:
        self.urls = urls
        self.rabbit = rabbit

    def url(self, service: str, path: str) -> str:
        return self.urls[service].rstrip("/") + path

    def request(
        self,
        service: str,
        method: str,
        path: str,
        body: Any = None,
        token: str | None = None,
        headers: dict[str, str] | None = None,
        request_id: str | None = None,
    ) -> Response:
        request_headers = dict(headers or {})
        request_headers.setdefault("X-Request-Id", request_id or str(uuid.uuid4()))
        return http_request(
            method,
            self.url(service, path),
            body=body,
            token=token,
            headers=request_headers,
        )

    def register_and_verify(self, email: str, password: str, phone: str | None = None, request_id: str | None = None) -> str:
        payload: dict[str, Any] = {"email": email, "password": password}
        if phone:
            payload["phone"] = phone
        response = self.request("identity", "POST", "/api/v1/identity/register", payload, request_id=request_id)
        assert response.status == 201, response.text
        user_id = response.json["user_id"]
        token = psql(
            "SELECT payload->'data'->'payload'->>'token' FROM identity.outbox "
            "WHERE payload->'data'->>'template' = 'email_verification' "
            f"AND payload->'data'->>'recipient' = {sql_literal(email)} "
            "ORDER BY id DESC LIMIT 1"
        )
        assert token, "verification token was not published"
        verify = self.request("identity", "POST", "/api/v1/identity/email/verify", {"token": token})
        assert verify.status == 204, verify.text
        return user_id

    def sign_in(self, email: str, password: str, org_id: str | None = None) -> str:
        body: dict[str, Any] = {"email": email, "password": password}
        if org_id:
            body["org_id"] = org_id
        response = self.request("identity", "POST", "/api/v1/identity/sign-in", body)
        assert response.status == 200, response.text
        return response.json["session_token"]

    def create_admin(self, email: str, password: str = "password123") -> tuple[str, str]:
        user_id = self.register_and_verify(email, password)
        psql(f"UPDATE identity.users SET is_admin = true WHERE id = {sql_literal(user_id)}::uuid")
        return self.sign_in(email, password), user_id

    def create_organiser(self, admin_token: str, org_name: str) -> dict[str, str]:
        email = unique_email("organiser")
        user_id = self.register_and_verify(email, "password123")
        token = self.sign_in(email, "password123")
        created = self.request(
            "identity",
            "POST",
            "/api/v1/identity/organisations",
            {"name": org_name},
            token=token,
        )
        assert created.status == 201, created.text
        org_id = created.json["org_id"]
        approve = self.request(
            "identity",
            "POST",
            "/api/v1/identity/admin/organisers/approve",
            {"org_id": org_id, "decision": "approve"},
            token=admin_token,
        )
        assert approve.status == 204, approve.text
        org_token = self.sign_in(email, "password123", org_id)
        return {"email": email, "user_id": user_id, "token": org_token, "org_id": org_id}

    def add_staff(self, organiser: dict[str, str]) -> dict[str, str]:
        email = unique_email("staff")
        user_id = self.register_and_verify(email, "password123")
        added = self.request(
            "identity",
            "POST",
            f"/api/v1/identity/organisations/{organiser['org_id']}/members",
            {"user_id": user_id, "role": "staff"},
            token=organiser["token"],
        )
        assert added.status == 201, added.text
        token = self.sign_in(email, "password123", organiser["org_id"])
        return {"email": email, "user_id": user_id, "token": token}

    def guest_tokens(self, phones: list[str]) -> list[str]:
        for phone in phones:
            response = self.request("identity", "POST", "/api/v1/identity/guest/otp", {"phone": phone})
            assert response.status == 202, response.text
        values = ",".join(sql_literal(phone) for phone in phones)
        rows = psql(
            "SELECT DISTINCT ON (payload->'data'->>'recipient') "
            "(payload->'data'->>'recipient') || '|' || (payload->'data'->'payload'->>'code') "
            "FROM identity.outbox WHERE payload->'data'->>'template' = 'guest_otp' "
            f"AND payload->'data'->>'recipient' IN ({values}) "
            "ORDER BY payload->'data'->>'recipient', id DESC"
        )
        codes = dict(line.split("|", 1) for line in rows.splitlines() if line)
        tokens: list[str] = []
        for phone in phones:
            code = codes.get(phone)
            assert code, f"OTP code missing for {phone}"
            verified = self.request(
                "identity",
                "POST",
                "/api/v1/identity/guest/verify",
                {"phone": phone, "code": code, "national_id": f"ID-{phone}"},
            )
            assert verified.status == 200, verified.text
            tokens.append(verified.json["guest_token"])
        return tokens

    def guest_token(
        self,
        phone: str,
        request_id: str | None = None,
        national_id: str | None = None,
        passport_number: str | None = None,
    ) -> str:
        response = self.request(
            "identity",
            "POST",
            "/api/v1/identity/guest/otp",
            {"phone": phone},
            request_id=request_id,
        )
        assert response.status == 202, response.text
        canonical = phone
        code = psql(
            "SELECT payload->'data'->'payload'->>'code' FROM identity.outbox "
            "WHERE payload->'data'->>'template' = 'guest_otp' "
            f"AND payload->'data'->>'recipient' = {sql_literal(canonical)} "
            "ORDER BY id DESC LIMIT 1"
        )
        assert code, "guest OTP code was not published"
        verify_body: dict[str, Any] = {"phone": phone, "code": code}
        if passport_number is not None:
            verify_body["passport_number"] = passport_number
        else:
            verify_body["national_id"] = national_id or f"ID-{phone}"
        verified = self.request(
            "identity",
            "POST",
            "/api/v1/identity/guest/verify",
            verify_body,
        )
        assert verified.status == 200, verified.text
        return verified.json["guest_token"]

    def create_event(
        self,
        organiser_token: str,
        *,
        name: str,
        price_cents: int,
        capacity: int,
        starts_at: str,
        ends_at: str,
        on_sale_from: str,
        on_sale_to: str,
    ) -> dict[str, str]:
        draft = self.request(
            "events",
            "POST",
            "/api/v1/events/events",
            {
                "name": name,
                "description": "E2E event",
                "venue_name": "Main Hall <b>",
                "timezone": "UTC",
                "starts_at": starts_at,
                "ends_at": ends_at,
            },
            token=organiser_token,
        )
        assert draft.status == 201, draft.text
        event_id = draft.json["id"]
        ticket_type = self.request(
            "events",
            "POST",
            f"/api/v1/events/events/{event_id}/ticket-types",
            {
                "name": "General",
                "price_cents": price_cents,
                "currency_code": "KES",
                "capacity": capacity,
                "on_sale_from": on_sale_from,
                "on_sale_to": on_sale_to,
                "on_sale": True,
            },
            token=organiser_token,
        )
        assert ticket_type.status == 201, ticket_type.text
        return {"event_id": event_id, "ticket_type_id": ticket_type.json["id"]}

    def setup_published_event(
        self,
        *,
        event_name: str,
        price_cents: int,
        capacity: int,
    ) -> dict[str, Any]:
        admin_token, _ = self.create_admin(unique_email("admin"))
        organiser = self.create_organiser(admin_token, f"{event_name} Org")
        staff = self.add_staff(organiser)
        now = datetime.now(timezone.utc)
        event = self.create_event(
            organiser["token"],
            name=event_name,
            price_cents=price_cents,
            capacity=capacity,
            starts_at=(now + timedelta(hours=1)).replace(microsecond=0).isoformat().replace("+00:00", "Z"),
            ends_at=(now + timedelta(hours=2)).replace(microsecond=0).isoformat().replace("+00:00", "Z"),
            on_sale_from=(now - timedelta(hours=1)).replace(microsecond=0).isoformat().replace("+00:00", "Z"),
            on_sale_to=(now + timedelta(days=1)).replace(microsecond=0).isoformat().replace("+00:00", "Z"),
        )
        assign = self.request(
            "events",
            "POST",
            f"/api/v1/events/events/{event['event_id']}/staff",
            {"user_id": staff["user_id"]},
            token=organiser["token"],
        )
        assert assign.status == 201, assign.text
        if price_cents > 0:
            self.pay_deposit(
                organiser["org_id"],
                event["event_id"],
                price_cents * capacity,
                organiser["token"],
            )
        published = self.request(
            "events",
            "POST",
            f"/api/v1/events/events/{event['event_id']}/publish",
            token=organiser["token"],
        )
        assert published.status == 200, published.text
        self.wait_event_projected(event["event_id"], event["ticket_type_id"])
        wait_until(
            lambda: psql(
                "SELECT count(*) FROM ticketing.event_staff WHERE event_id = "
                f"{sql_literal(event['event_id'])}::uuid"
            ) == "1",
            "staff projection into Ticketing",
        )
        return {
            "admin_token": admin_token,
            "organiser": organiser,
            "staff": staff,
            "event": event,
        }

    def wait_event_projected(self, event_id: str, ticket_type_id: str) -> None:
        wait_until(
            lambda: psql(
                f"SELECT count(*) FROM booking.inventory WHERE ticket_type_id = {sql_literal(ticket_type_id)}::uuid"
            ) == "1"
            and psql(
                f"SELECT count(*) FROM ticketing.events WHERE event_id = {sql_literal(event_id)}::uuid"
            ) == "1",
            "event projection into Booking and Ticketing",
        )

    def configure_fake(
        self,
        mode: str = "success",
        delay_ms: int = 0,
        duplicate_count: int = 1,
        reset: bool = False,
    ) -> None:
        response = http_request(
            "POST",
            self.urls["fake"] + "/v1/config",
            {
                "default_mode": mode,
                "delay_ms": delay_ms,
                "duplicate_count": duplicate_count,
                "reset": reset,
            },
        )
        assert response.status == 200, response.text

    def hold_and_checkout(
        self,
        guest_token: str,
        event: dict[str, str],
        *,
        email: str | None = None,
        national_id: str | None = None,
    ) -> dict[str, Any]:
        hold = self.request(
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
        guest: dict[str, Any] = {"email": email or unique_email("buyer")}
        if national_id is not None:
            guest["national_id"] = national_id
        checkout = self.request(
            "booking",
            "POST",
            "/api/v1/booking/checkout",
            {"hold_token": hold_token, "guest": guest},
            token=guest_token,
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert checkout.status == 201, checkout.text
        return {"hold_token": hold_token, "order": checkout.json}

    def wait_invoice(self, order_id: str) -> None:
        wait_until(
            lambda: psql(
                "SELECT count(*) FROM billing.invoices WHERE order_id = "
                f"{sql_literal(order_id)}::uuid"
            ) == "1",
            "invoice creation from order.created",
        )

    def start_payment(
        self,
        order_id: str,
        amount_cents: int = 10000,
        token: str | None = None,
    ) -> dict[str, Any]:
        assert token, "bearer token is required to start a payment"
        response = self.request(
            "billing",
            "POST",
            "/api/v1/billing/payments",
            {
                "order_id": order_id,
                "amount_cents": amount_cents,
                "currency_code": "KES",
                "provider": "fake",
                "phone": "+254700000001",
            },
            token=token,
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert response.status == 202, response.text
        return response.json

    def wait_order_status(self, order_id: str, status: str, timeout: float = 30.0) -> dict[str, Any]:
        response = wait_until(
            lambda: (lambda r: r.json if r.status == 200 and r.json.get("status") == status else None)(
                self.request("booking", "GET", f"/api/v1/booking/orders/{order_id}")
            ),
            f"order {order_id} status {status}",
            timeout=timeout,
        )
        return response

    def wait_ticket(self, order_id: str, timeout: float = 30.0) -> tuple[str, str]:
        def query() -> tuple[str, str] | None:
            rows = psql(
                "SELECT ticket_id::text || '|' || code FROM ticketing.tickets WHERE order_id = "
                f"{sql_literal(order_id)}::uuid ORDER BY created_at LIMIT 1"
            )
            if not rows:
                return None
            ticket_id, code = rows.split("|", 1)
            return ticket_id, code

        return wait_until(query, f"ticket issued for order {order_id}", timeout=timeout)

    def wait_notification_sent(self, template: str, status: str = "sent") -> None:
        wait_until(
            lambda: psql(
                "SELECT count(*) FROM notifications.deliveries WHERE template = "
                f"{sql_literal(template)} AND status = {sql_literal(status)}"
            ) != "0",
            f"notification delivery {template} status {status}",
        )

    def pay_deposit(
        self,
        org_id: str,
        event_id: str,
        expected_gross_cents: int,
        token: str,
    ) -> None:
        required = max(200000, (expected_gross_cents * 5 + 99) // 100)
        response = self.request(
            "billing",
            "POST",
            "/api/v1/billing/deposits",
            {
                "event_id": event_id,
                "org_id": org_id,
                "expected_gross_cents": expected_gross_cents,
                "amount_cents": required,
                "currency_code": "KES",
                "provider": "fake",
                "phone": "+254700000001",
            },
            token=token,
            headers={"Idempotency-Key": str(uuid.uuid4())},
        )
        assert response.status == 202, response.text
        wait_until(
            lambda: self.request(
                "billing",
                "GET",
                f"/api/v1/billing/deposits?event_id={event_id}",
                token=token,
            ).json.get("state")
            == "held",
            "deposit held",
        )
