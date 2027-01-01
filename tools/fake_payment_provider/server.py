"""
Fake payment provider: simulates a payment provider (M-Pesa/card-like) with
asynchronous webhooks, duplicate/delayed/lost/forged/wrong-amount callbacks,
slow responses, refunds with configurable failure, and a status-query endpoint
for reconciliation.

Stdlib only. Threaded server. Webhook delivery happens in background threads.
"""

import hashlib
import hmac
import json
import logging
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Dict, List, Optional
from urllib import request as urllib_request
from urllib.error import URLError

logger = logging.getLogger("fake_payment_provider")


# ---------------------------------------------------------------------------
# In-memory store
# ---------------------------------------------------------------------------

class PaymentStore:
    """Thread-safe in-memory store for payments and refunds."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        # payment_ref -> record
        self.payments: Dict[str, Dict[str, Any]] = {}
        self.refunds: Dict[str, Dict[str, Any]] = {}

    def add_payment(self, ref: str, record: Dict[str, Any]) -> None:
        with self._lock:
            self.payments[ref] = record

    def get_payment(self, ref: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            return self.payments.get(ref)

    def set_payment_status(self, ref: str, status: str) -> None:
        with self._lock:
            if ref in self.payments:
                self.payments[ref]["status"] = status

    def add_refund(self, ref: str, record: Dict[str, Any]) -> None:
        with self._lock:
            self.refunds[ref] = record

    def get_refund(self, ref: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            return self.refunds.get(ref)

    def list_payments(self) -> List[Dict[str, Any]]:
        with self._lock:
            return list(self.payments.values())


# ---------------------------------------------------------------------------
# Webhook delivery
# ---------------------------------------------------------------------------

class WebhookScheduler:
    """Schedules webhook deliveries to the configured callback URL."""

    def __init__(self, store: PaymentStore, default_secret: str = "fake-secret") -> None:
        self.store = store
        self.default_secret = default_secret

    def schedule(
        self,
        payment_ref: str,
        callback_url: str,
        mode: str,
        duplicate_count: int = 1,
        delay_ms: int = 0,
        secret: Optional[str] = None,
        amount_cents: Optional[int] = None,
    ) -> None:
        """Schedule one or more webhook deliveries in a background thread."""

        def _deliver() -> None:
            time.sleep(delay_ms / 1000.0)
            record = self.store.get_payment(payment_ref)
            if record is None:
                logger.warning("Payment %s not found at delivery time", payment_ref)
                return

            # Determine what to send
            result = record.get("status", "pending")
            if mode == "fail":
                result = "failed"
            else:
                result = "succeeded"
            self.store.set_payment_status(payment_ref, result)

            # Build payload
            payload = {
                "payment_ref": payment_ref,
                "result": result,
                "amount_cents": amount_cents if amount_cents is not None else record.get("amount_cents", 0),
                "currency_code": record.get("currency_code", "KES"),
                "occurred_at": _utc_now_iso(),
            }

            # Sign it
            sig_secret = self.default_secret
            if mode == "forged":
                sig_secret = "wrong-secret"  # intentionally wrong
            elif secret:
                sig_secret = secret

            signature = _hmac_sign(_canonical_json(payload), sig_secret)

            # Send (with possible duplicates)
            for i in range(max(1, duplicate_count)):
                try:
                    _post_webhook(callback_url, payload, signature)
                except Exception as exc:
                    logger.debug("Webhook delivery %d for %s failed: %s", i, payment_ref, exc)

                # Small gap between duplicates to simulate real-world retries
                if i < duplicate_count - 1:
                    time.sleep(0.05)

        thread = threading.Thread(target=_deliver, daemon=True)
        thread.start()


def _utc_now_iso() -> str:
    """Return current UTC time as ISO-8601 string."""
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def _canonical_json(payload: Dict[str, Any]) -> bytes:
    """Canonical JSON: sorted keys, compact separators, ASCII escaping, no newline."""
    return json.dumps(payload, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode()


def _hmac_sign(payload: bytes, secret: str) -> str:
    """Compute HMAC-SHA256 signature of payload using the given secret."""
    return hmac.new(secret.encode(), payload, hashlib.sha256).hexdigest()


def _post_webhook(url: str, payload: Dict, signature: str) -> None:
    """POST a JSON payload to the callback URL with signature header."""
    data = json.dumps(payload).encode()
    req = urllib_request.Request(
        url,
        data=data,
        headers={
            "Content-Type": "application/json",
            "X-Fake-Signature": signature,
            "X-Fake-Provider": "fake-payment-provider",
        },
        method="POST",
    )
    try:
        with urllib_request.urlopen(req, timeout=5) as resp:
            logger.info("Webhook delivered to %s -> %d", url, resp.status)
    except URLError as exc:
        logger.warning("Webhook delivery to %s failed: %s", url, exc)


# ---------------------------------------------------------------------------
# HTTP handler
# ---------------------------------------------------------------------------

class FakeProviderHandler(BaseHTTPRequestHandler):
    """Handles all fake provider endpoints."""

    # Injected by the server factory
    store: PaymentStore = None  # type: ignore
    scheduler: WebhookScheduler = None  # type: ignore
    default_callback_url: str = ""
    default_mode: str = "success"
    default_delay_ms: int = 0
    default_duplicate_count: int = 1
    default_slow_response_ms: int = 0

    def log_message(self, fmt: str, *args: Any) -> None:  # noqa: N802
        logger.debug(fmt, *args)

    def _read_body(self) -> Dict[str, Any]:
        length = int(self.headers.get("Content-Length", 0))
        raw = self.rfile.read(length) if length else b""
        if not raw:
            return {}
        return json.loads(raw.decode())

    def _write_json(self, status_code: int, data: Dict[str, Any]) -> None:
        body = json.dumps(data).encode()
        self.send_response(status_code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    # --- GET /health ---
    def do_GET(self) -> None:  # noqa: N802
        if self.path == "/health":
            self._write_json(200, {"status": "ok"})
            return

        if self.path == "/v1/config":
            self._write_json(200, self._config())
            return

        # Status query for reconciliation
        if self.path.startswith("/v1/payments/") and self.path.endswith("/status"):
            ref = self.path[len("/v1/payments/"):-len("/status")]
            record = self.store.get_payment(ref)
            if record is None:
                self._write_json(404, {"error": "payment not found"})
                return
            self._write_json(200, {"payment_ref": ref, **record})
            return

        # List all payments
        if self.path == "/v1/payments":
            self._write_json(200, {"payments": self.store.list_payments()})
            return

        # List refunds
        if self.path == "/v1/refunds":
            with self.store._lock:
                refunds = list(self.store.refunds.values())
            self._write_json(200, {"refunds": refunds})
            return

        self._write_json(404, {"error": "not found"})

    # --- POST /v1/payments ---
    def do_POST(self) -> None:  # noqa: N802
        if self.path == "/v1/config":
            self._handle_config(self._read_body())
            return

        if self.path == "/v1/payments":
            body = self._read_body()
            self._handle_payment(body)
            return

        if self.path == "/v1/refunds":
            body = self._read_body()
            self._handle_refund(body)
            return

        self._write_json(404, {"error": "not found"})

    def _config(self) -> Dict[str, Any]:
        return {
            "default_mode": self.default_mode,
            "default_delay_ms": self.default_delay_ms,
            "default_duplicate_count": self.default_duplicate_count,
            "default_slow_response_ms": self.default_slow_response_ms,
        }

    def _handle_config(self, body: Dict[str, Any]) -> None:
        cls = self.__class__
        if "default_mode" in body:
            cls.default_mode = str(body["default_mode"])
        if "delay_ms" in body:
            cls.default_delay_ms = int(body["delay_ms"])
        if "duplicate_count" in body:
            cls.default_duplicate_count = int(body["duplicate_count"])
        if "default_slow_response_ms" in body:
            cls.default_slow_response_ms = int(body["default_slow_response_ms"])
        if body.get("reset"):
            with self.store._lock:
                self.store.payments.clear()
                self.store.refunds.clear()
        self._write_json(200, self._config())

    def _write_payment_response(self, status_code: int, payload: Dict[str, Any], slow_response_ms: int) -> None:
        if slow_response_ms > 0:
            time.sleep(slow_response_ms / 1000.0)
        self._write_json(status_code, payload)

    def _handle_payment(self, body: Dict[str, Any]) -> None:
        # Extract configuration (per-request overrides default)
        mode = body.get("mode", self.default_mode)
        amount_cents = int(body.get("amount_cents", 0))
        currency_code = body.get("currency_code", "KES")
        callback_url = body.get("callback_url") or self.default_callback_url
        duplicate_count = int(body.get("duplicate_count", self.default_duplicate_count))
        delay_ms = int(body.get("delay_ms", self.default_delay_ms))
        slow_response_ms = int(body.get("slow_response_ms", self.default_slow_response_ms))
        secret = body.get("secret")
        client_reference = body.get("client_reference")

        ref = str(client_reference) if client_reference else str(uuid.uuid4())
        existing = self.store.get_payment(ref)
        if existing is not None:
            self._write_payment_response(
                202,
                {
                    "payment_ref": ref,
                    "status": existing.get("status"),
                    "mode": existing.get("mode"),
                },
                slow_response_ms,
            )
            return

        if mode == "lost":
            # Payment succeeds at the provider, but no webhook fires; reconciliation needed.
            self.store.add_payment(ref, {
                "status": "succeeded",
                "amount_cents": amount_cents,
                "currency_code": currency_code,
                "mode": mode,
                "created_at": _utc_now_iso(),
            })
            self._write_payment_response(
                202,
                {"payment_ref": ref, "status": "succeeded", "mode": "lost"},
                slow_response_ms,
            )
            return

        if mode == "fail":
            self.store.add_payment(ref, {
                "status": "pending",
                "amount_cents": amount_cents,
                "currency_code": currency_code,
                "mode": mode,
                "created_at": _utc_now_iso(),
            })
            self.scheduler.schedule(
                payment_ref=ref,
                callback_url=callback_url,
                mode="fail",
                duplicate_count=duplicate_count,
                delay_ms=delay_ms,
                secret=secret,
                amount_cents=amount_cents,
            )
            self._write_payment_response(
                202,
                {"payment_ref": ref, "status": "pending", "mode": "fail"},
                slow_response_ms,
            )
            return

        # Default: success (or duplicate/delayed/early variants)
        self.store.add_payment(ref, {
            "status": "pending",
            "amount_cents": amount_cents,
            "currency_code": currency_code,
            "mode": mode,
            "created_at": _utc_now_iso(),
        })
        callback_amount = amount_cents + 1 if mode == "wrong_amount" else amount_cents
        self.scheduler.schedule(
            payment_ref=ref,
            callback_url=callback_url,
            mode=mode,
            duplicate_count=duplicate_count,
            delay_ms=delay_ms,
            secret=secret,
            amount_cents=callback_amount,
        )
        self._write_payment_response(
            202,
            {"payment_ref": ref, "status": "pending", "mode": mode},
            slow_response_ms,
        )

    def _handle_refund(self, body: Dict[str, Any]) -> None:
        payment_ref = body.get("payment_ref", "")
        amount_cents = int(body.get("amount_cents", 0))
        mode = body.get("mode", "success")

        refund_ref = str(uuid.uuid4())

        if mode == "fail":
            # Simulate refund failure (closed/changed account)
            record = {
                "refund_ref": refund_ref,
                "payment_ref": payment_ref,
                "amount_cents": amount_cents,
                "status": "failed",
                "reason": "REFUND_DECLINED_ACCOUNT_CLOSED",
                "created_at": _utc_now_iso(),
            }
            self.store.add_refund(refund_ref, record)
            self._write_json(200, record)
            return

        record = {
            "refund_ref": refund_ref,
            "payment_ref": payment_ref,
            "amount_cents": amount_cents,
            "status": "completed",
            "created_at": _utc_now_iso(),
        }
        self.store.add_refund(refund_ref, record)
        self._write_json(200, record)


# ---------------------------------------------------------------------------
# Server factory
# ---------------------------------------------------------------------------

def create_server(
    host: str = "0.0.0.0",
    port: int = 8091,
    default_secret: str = "fake-secret",
    default_callback_url: str = "http://localhost:8081/api/v1/billing/callbacks/fake",
    default_mode: str = "success",
    default_delay_ms: int = 0,
    default_duplicate_count: int = 1,
    default_slow_response_ms: int = 0,
) -> ThreadingHTTPServer:
    """Create and configure the threaded HTTP server."""
    store = PaymentStore()
    scheduler = WebhookScheduler(store, default_secret)

    handler_class = type(
        "BoundHandler",
        (FakeProviderHandler,),
        {
            "store": store,
            "scheduler": scheduler,
            "default_callback_url": default_callback_url,
            "default_mode": default_mode,
            "default_delay_ms": default_delay_ms,
            "default_duplicate_count": default_duplicate_count,
            "default_slow_response_ms": default_slow_response_ms,
        },
    )

    server = ThreadingHTTPServer((host, port), handler_class)
    return server


def main() -> None:
    import argparse

    parser = argparse.ArgumentParser(description="Run the fake payment provider")
    parser.add_argument("--port", type=int, default=8091, help="Port to listen on (default: 8091)")
    parser.add_argument("--host", default="0.0.0.0", help="Host to bind (default: 0.0.0.0)")
    parser.add_argument("--secret", default="fake-secret", help="HMAC secret for webhook signatures")
    parser.add_argument(
        "--callback-url",
        default="http://localhost:8081/api/v1/billing/callbacks/fake",
        help="Default callback URL for webhooks",
    )
    parser.add_argument(
        "--default-mode",
        default="success",
        choices=["success", "fail", "duplicate", "delayed", "lost", "forged", "wrong_amount", "early"],
        help="Default callback mode when not specified per-request",
    )
    args = parser.parse_args()

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(name)s %(levelname)s %(message)s")

    server = create_server(
        host=args.host,
        port=args.port,
        default_secret=args.secret,
        default_callback_url=args.callback_url,
        default_mode=args.default_mode,
    )

    logger.info("Fake payment provider listening on %s:%d", args.host, args.port)
    logger.info("Default callback URL: %s", args.callback_url)
    logger.info("Default mode: %s", args.default_mode)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        logger.info("Shutting down")


if __name__ == "__main__":
    main()
