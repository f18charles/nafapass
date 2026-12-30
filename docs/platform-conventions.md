# Platform Conventions

This document standardizes the cross-cutting technical conventions that every service (Booking, Ticketing, Billing, Identity, Events, Notifications) must implement identically. All services follow the same patterns regardless of language (Rust, Java, Go).

See ADR 021 for the decision record.

---

## 1. Health Endpoints

| Endpoint | Purpose | Behaviour |
|---|---|---|
| `GET /health/live` | Liveness probe (Kubernetes `livenessProbe`) | Returns 200 OK if process is up. **No** downstream dependency checks. |
| `GET /health/ready` | Readiness probe (Kubernetes `readinessProbe`) | Returns 200 OK only if **all required dependencies** are reachable: PostgreSQL, Redis (if used), RabbitMQ (if used). Returns 503 if any required dependency is unavailable. |

**Response format (both):**
```json
{ "status": "ok" }
```

---

## 2. Metrics Endpoint

| Endpoint | Format | Content |
|---|---|---|
| `GET /metrics` | Prometheus text exposition | Standard counters/histograms listed below. |

**Required metrics (same names/labels across all services):**

| Metric | Type | Labels | Description |
|---|---|---|---|
| `http_requests_total` | Counter | `method`, `path`, `status` | Total HTTP requests handled. |
| `http_request_duration_seconds` | Histogram | `method`, `path` | Request latency in seconds. |
| `outbox_backlog` | Gauge | `topic` | Number of unpublished outbox messages per topic. |
| `inbox_duplicates_total` | Counter | `consumer` | Total duplicate inbox messages ignored. |
| `domain_<entity>_total` | Counter | `entity`, `action` | Domain events (e.g., `domain_order_total{entity="order",action="created"}`). |

**Additional:** Services may add domain-specific metrics but must prefix with `domain_`.

---

## 3. Request ID Propagation

**Header:** `X-Request-Id` (UUID v4 string).

1. **Incoming:** Read `X-Request-Id` from request headers. If missing or invalid, generate a new UUID v4.
2. **Outgoing:** Include `X-Request-Id` in every response header.
3. **Error payload:** Include `request_id` in the standard error envelope.
4. **Logging:** Every structured log entry must include `"request_id"`.
5. **Outbound calls:** Propagate `X-Request-Id` to downstream HTTP/RPC calls and event envelopes (`request_id` field in the standard event envelope).

---

## 4. Standard Error Envelope

All HTTP error responses (4xx, 5xx) must use this JSON shape:

```json
{
  "code": "service.scoped.error_code",
  "message": "Human-readable description",
  "request_id": "uuid-v4"
}
```

- `code`: Service-scoped identifier (e.g., `booking.seat_unavailable`, `billing.payment_declined`, `identity.invalid_otp`).
- `message`: User-facing description; **never** includes internal stack traces or secrets.
- `request_id`: The `X-Request-Id` for the request.

Success responses (2xx) do **not** use this envelope.

---

## 5. Money and Timestamps

| Type | Rule |
|---|---|
| Money | Stored and transferred as **integer cents** (e.g., KES 100.00 → `10000`). Never use floats. Include `currency_code` (ISO 4217) where applicable. |
| Timestamps | Stored in PostgreSQL as `TIMESTAMPTZ` (UTC). Transferred as ISO-8601 UTC strings (`2026-12-31T12:00:00Z`) or `google.protobuf.Timestamp`. |

---

## 6. Transactional Outbox & Idempotent Inbox

Every service owns its own `outbox` and `inbox` tables in its schema.

### 6.1 Outbox Table (per service schema)

```sql
CREATE TABLE outbox (
    id           BIGSERIAL PRIMARY KEY,
    routing_key  TEXT        NOT NULL,      -- message type / routing key
    payload      JSONB       NOT NULL,      -- full message payload
    headers      JSONB       NOT NULL DEFAULT '{}', -- correlation_id, request_id, etc.
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,                -- NULL until successfully published
    attempts     INT         NOT NULL DEFAULT 0
);

CREATE INDEX idx_outbox_unpublished ON outbox (created_at) WHERE published_at IS NULL;
```

**Write rule:** Insert into `outbox` in the **same DB transaction** as the domain change that triggers the message.

**Publish rule:** A background worker (or transactional publisher) reads unpublished rows ordered by `created_at`, publishes to RabbitMQ, then updates `published_at = now()`. On transient failure, increment `attempts` and retry with exponential backoff. Messages with `attempts > 10` are logged for manual intervention.

### 6.2 Inbox Table (per service schema)

```sql
CREATE TABLE inbox (
    message_id   UUID        PRIMARY KEY,
    consumer     TEXT        NOT NULL,      -- e.g., 'booking.order_paid_consumer'
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

**Consume rule:** When a message arrives, attempt to insert its `message_id` into `inbox`. If insert succeeds (no PK conflict), process the message. If PK conflict, the message is a duplicate — ignore it silently.

**Out-of-order handling:** Each consumer tracks the highest `aggregate_version` or `occurred_at` it has processed per `aggregate_id`. Messages with older version/timestamp are ignored.

---

## 7. Idempotency Keys

### 7.1 Header
- `Idempotency-Key` (string, typically UUID v4 or opaque token)
- Required on **all endpoints that create or charge something** (POST `/orders`, POST `/payments`, POST `/deposits`, etc.).

### 7.2 Storage Table (per service schema)

```sql
CREATE TABLE idempotency_keys (
    key             TEXT        PRIMARY KEY,
    endpoint        TEXT        NOT NULL,   -- e.g., 'POST /api/v1/booking/checkout'
    request_hash    BYTEA       NOT NULL,   -- SHA-256 of canonical request body
    response_code   INT,                    -- HTTP status of original response
    response_body   JSONB,                  -- cached response body
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ NOT NULL    -- created_at + TTL
);

CREATE INDEX idx_idempotency_expires ON idempotency_keys (expires_at);
```

### 7.3 Behaviour
1. On request with `Idempotency-Key`, compute `request_hash` (SHA-256 of canonical JSON).
2. If key not found: process normally, store `key`, `endpoint`, `request_hash`, `response_code`, `response_body`, `expires_at = now() + 24h`. Return response.
3. If key found:
   - If `request_hash` matches: return cached `response_code` + `response_body` immediately.
   - If `request_hash` differs: return **409 Conflict** with error code `idempotency.key_mismatch`.
4. A background job purges rows where `expires_at < now()`.

### 7.4 TTL
- Default: 24 hours. Configurable per service.
- Must be long enough to cover client retry windows (e.g., mobile app retries with exponential backoff).

---

## 8. Log Hygiene

**Never log:**
- Secrets (API keys, DB passwords, JWT secrets, signing keys)
- Passwords, OTP codes, magic links, single-use tokens
- Raw payment provider tokens, webhook signatures, card PANs
- PII beyond what is strictly necessary for correlation (`request_id`, `user_id` OK; full names, emails, phones NOT OK)

**Structured log format (JSON, one line per entry):**

```json
{
  "timestamp": "2026-12-31T12:00:00.123Z",
  "level": "INFO",
  "service": "booking",
  "request_id": "550e8400-e29b-41d4-a716-446655440000",
  "message": "Hold placed for 2 seats",
  "fields": {
    "event_id": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
    "seat_count": 2
  }
}
```

- `fields` object for additional structured context (optional).
- No ANSI colours, no pretty-printing, no multi-line stack traces in production logs.

---

## Reference: Service Dependency Matrix

| Service | PostgreSQL | Redis | RabbitMQ | Notes |
|---|---|---|---|---|
| Identity | ✅ | ✅ (sessions, OTP) | ✅ (outbox/inbox) | |
| Events | ✅ | | ✅ (outbox/inbox) | |
| Booking | ✅ | ✅ (seat holds) | ✅ (outbox/inbox) | Redis Lua scripts for holds |
| Billing | ✅ | | ✅ (outbox/inbox) | |
| Ticketing | ✅ | | ✅ (outbox/inbox) | |
| Notifications | ✅ | | ✅ (outbox/inbox, consumer) | |

---

## CI Enforcement

The CI pipeline (`tools/ci/detect_changes.py` and `.github/workflows/ci.yml`) will verify:
- Every service has `/health/live`, `/health/ready`, `/metrics`.
- OpenAPI specs include standard error envelope and idempotency header on mutating endpoints.
- Outbox/inbox table schemas match the reference SQL above.
- No committed `.env` files or secrets in logs.

---

*End of Platform Conventions.*
