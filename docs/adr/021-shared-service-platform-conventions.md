# ADR 021: Shared service platform conventions

- Status: Accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

All six services (Booking, Ticketing, Billing, Identity, Events, Notifications) must implement identical cross-cutting technical conventions for health, metrics, request IDs, outbox/inbox, idempotency, money/timestamps, and log hygiene. Without a single written spec, each language (Rust, Java, Go) would diverge.

## Decision

We will document all eight conventions in a single specification at `docs/platform-conventions.md` with reference SQL snippets for outbox, inbox, and idempotency tables. Every service scaffolding issue must link to and follow this spec.

### 1. Health endpoints
- `GET /health/live` — returns 200 if process is up; no downstream checks.
- `GET /health/ready` — returns 200 only if DB, Redis, RabbitMQ dependencies are reachable (as applicable per service).

### 2. Metrics endpoint
- `GET /metrics` — Prometheus text format.
- Standard counters/histograms: `http_requests_total{method,path,status}`, `http_request_duration_seconds{method,path}`, `outbox_backlog`, `inbox_duplicates_total`, `domain_<entity>_total{action}`.
- All services expose the same metric names and label sets.

### 3. Request ID propagation
- Read incoming `X-Request-Id` (UUID v4); if missing, generate one.
- Echo in response header `X-Request-Id`.
- Include in standard error payload and all structured log entries.
- Propagate to outbound HTTP/RPC calls and event envelopes (`request_id` field).

### 4. Standard error envelope
- HTTP responses: `{ "code": string, "message": string, "request_id": string }`.
- `code` is service-scoped (e.g., `booking.seat_unavailable`, `billing.payment_declined`).

### 5. Money and timestamps
- Money stored and transferred as integer cents (never floats). Currency code where applicable.
- Timestamps stored and transferred in UTC (ISO-8601 or RFC3339 / `google.protobuf.Timestamp`).

### 6. Transactional outbox & idempotent inbox
- **Outbox table** (per service schema): `id BIGSERIAL PK, routing_key TEXT, payload JSONB, headers JSONB, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), published_at TIMESTAMPTZ, attempts INT NOT NULL DEFAULT 0`.
- **Inbox table** (per service schema): `message_id UUID PK, consumer TEXT NOT NULL, processed_at TIMESTAMPTZ NOT NULL DEFAULT now()`.
- Consumers record processed `message_id` and ignore updates older than the held `aggregate_version` or `occurred_at`.

### 7. Idempotency keys
- Header: `Idempotency-Key` (UUID string or opaque string).
- Scope: per API endpoint + key.
- Storage: dedicated `idempotency_keys` table (`key TEXT PK, endpoint TEXT NOT NULL, request_hash BYTEA, response_code INT, response_body JSONB, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), expires_at TIMESTAMPTZ`).
- TTL: 24 hours (configurable). Replay with same key returns original response. Mismatched payload with same key returns 409.

### 8. Log hygiene
- Never log secrets, passwords, OTP codes, single-use links, or raw payment provider tokens.
- Structured JSON logs with `request_id`, `level`, `timestamp`, `service`, `message`.

## Alternatives considered

- Distribute conventions across ADRs — rejected: single spec ensures consistency and is easier for new hires to review.
- Put SQL in ADR — rejected: ADR is a decision record; the detailed SQL lives in the platform spec file.

## Consequences

- Positive: uniform health/metrics/logging across languages; outbox/inbox patterns identical; easier ops and debugging.
- Negative: specification must be kept in sync when new services are added.
- Follow-up: M1 scaffolding issues will reference this spec; CI will enforce contract validation.
