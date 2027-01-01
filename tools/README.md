# Tools

Python developer and testing tooling for the event-booking-ms platform.

## CI Scripts (`tools/ci/`)

### Change Detection (`tools/ci/detect_changes.py`)

Computes changed paths vs. `main` (or base branch) and emits a JSON matrix of affected components.

**Usage:**
```bash
# Compare against main (default)
python tools/ci/detect_changes.py

# Compare against a specific base ref
python tools/ci/detect_changes.py --base v1.0 --head HEAD

# Output:
# {
#   "services": ["booking", "ticketing"],
#   "contracts": true,
#   "infra": false,
#   "tools": false
# }
```

**How it's used in CI:** The `detect-changes` job in `.github/workflows/ci.yml` runs this script to decide which language jobs to trigger.

---

### Contract Validation (`tools/ci/validate_contracts.py`)

Validates OpenAPI specs, Protobuf files, and JSON event schemas.

**Usage:**
```bash
python tools/ci/validate_contracts.py
```

**What it checks:**
- OpenAPI YAML specs (basic structure; full linting via `spectral` if available)
- Protobuf files (via `buf lint` if `buf.yaml` exists)
- JSON Schemas (via `ajv` if available)

**Exit code:** 0 if all valid, non-zero on any failure.

---

### Hygiene Checks (`tools/ci/check_hygiene.py`)

Scans for committed secrets and verifies required service files exist.

**Usage:**
```bash
python tools/ci/check_hygiene.py
```

**What it checks:**
- No committed `.env`, `*.key`, `*.pem`, `id_rsa*` files
- Each service has `README.md`, `.env.example`, `Dockerfile`, `migrations/`
- Skips `.env.example`, `.env.sample`, `.env.template` (allowed files)

**Exit code:** 0 if all checks pass, non-zero on any failure.

---

## Python Dependencies

```
ruff==0.4.0
pytest==8.2.0
```

Install:
```bash
pip install -r tools/requirements.txt
```

---

## Running Tests

```bash
# Run all CI script tests
pytest tools/ci/ -v

# Lint
ruff check tools/ci/
```

---

## Fake Payment Provider (`tools/fake_payment_provider/`)

A stdlib-only threaded HTTP server that simulates a payment provider (M-Pesa/card-like)
for Billing development and integration tests. Supports all configurable failure/replay/delay
modes from the design document edge cases.

### Standalone (no Docker)

```bash
cd tools
python -m fake_payment_provider --port 8091
# Webhooks will be delivered to http://localhost:8081/api/v1/billing/callbacks/fake by default.
# Override with --callback-url.
```

### Docker Compose

```bash
# Bring up the full stack including the fake provider
make up

# Or bring up only the fake provider
docker compose -f infra/compose.yaml up -d fake-payment-provider

# The fake provider is available at http://localhost:8091
# Billing passes its container callback URL when initiating payments.
```

### Endpoints

| Method | Path | Description |
|---|---|---|
| `GET` | `/health` | Liveness check. |
| `GET` | `/v1/config` | Current default mode/delay/duplicate settings. |
| `POST` | `/v1/config` | Test control: set default mode, delay_ms, duplicate_count, and reset store. |
| `POST` | `/v1/payments` | Create a pending payment; webhook fires after `delay_ms`. |
| `GET` | `/v1/payments` | List all payments. |
| `GET` | `/v1/payments/{ref}/status` | Status query for reconciliation. |
| `POST` | `/v1/refunds` | Simulate a refund; `mode=success` or `mode=fail`. |
| `GET` | `/v1/refunds` | List all refunds. |

### Per-request payment modes

| `mode` | Behaviour |
|---|---|
| `success` (default) | Webhook with `result=succeeded`. |
| `fail` | Webhook with `result=failed`. |
| `duplicate` | Send the same webhook `duplicate_count` times (default 1). |
| `delayed` | Webhook fires after `delay_ms` ms (for slow-provider scenarios). |
| `lost` | No webhook fires; reconciliation via `GET /v1/payments/{ref}/status`. |
| `forged` | Webhook signed with the wrong HMAC secret. |
| `wrong_amount` | Webhook carries an amount different from the request. |
| `early` | Webhook fires before the caller has saved the request (out-of-order test). |

Additional per-request fields: `client_reference`, `duplicate_count`, `delay_ms`,
`slow_response_ms`, `callback_url`, `secret`. When `client_reference` is supplied it is
used as `payment_ref`, and repeated requests with the same reference return the existing
payment. `POST /v1/config` also accepts `default_slow_response_ms`; the slow delay happens
after the payment record is accepted, so status queries can still recover it.

### Example

```bash
# Normal success
curl -X POST http://localhost:8091/v1/payments \
  -H "Content-Type: application/json" \
  -d '{"amount_cents": 5000, "currency_code": "KES", "mode": "success"}'

# Duplicate callbacks (5 identical webhooks)
curl -X POST http://localhost:8091/v1/payments \
  -H "Content-Type: application/json" \
  -d '{"amount_cents": 5000, "mode": "duplicate", "duplicate_count": 5, "callback_url": "http://localhost:8081/api/v1/billing/callbacks/fake"}'

# Lost callback (for reconciliation)
curl -X POST http://localhost:8091/v1/payments \
  -H "Content-Type: application/json" \
  -d '{"amount_cents": 5000, "mode": "lost"}'

# Forged signature
curl -X POST http://localhost:8091/v1/payments \
  -H "Content-Type: application/json" \
  -d '{"amount_cents": 5000, "mode": "forged"}'
```

---

## Load Testing Harness (`tools/load_tests/`)

Configurable high-concurrency scenarios for verifying platform invariants.
Stdlib only (uses `concurrent.futures`).

### Scenarios

| Scenario | Invariant verified | Description |
|---|---|---|
| `booking500` | No overselling | 500 unique guests compete for 50 seats; asserts exactly 50 hold successes. |
| `ticket20` | Single entry | 20 assigned gate staff scan one ticket code; asserts exactly 1 admission. |
| `notif_storm` | Priority queue | 1,000 cancellation recipients alongside 50 priority OTPs; asserts OTP p99 < bulk p99. |

### Usage

Local stack tests expect PostgreSQL, Redis, RabbitMQ, and all services on direct local
ports (`8081`-`8086`, `8091`). The CLI prepares the needed event, guest tokens, staff
token, ticket, and notification recipients before running scenarios.

```bash
# Run a single scenario
cd tools
python -m load_tests --scenario booking500

# Run all scenarios
cd tools
python -m load_tests --scenario all

# Optional: one gateway URL for all services
cd tools
python -m load_tests --scenario all --base-url http://localhost:8080

# JSON output
cd tools
python -m load_tests --scenario booking500 --json
```

The notification storm scenario seeds `notifications.recipient_links`, publishes through
the RabbitMQ management API, and measures delivery latency from `notifications.deliveries`.
Local stack bulk throttle defaults to 10 deliveries/s; tests can override
`NOTIFICATIONS_BULK_RATE_PER_SECOND` for faster feedback.

**Output includes:**
- pass/fail assertion for each scenario
- latency percentiles (p50/p90/p99/min/max)
- error distribution
- total duration

**Exit code:** 0 if all assertions pass, 1 if any assertion fails.

See [`tools/load_tests/BASELINE.md`](load_tests/BASELINE.md) for the recorded local
baseline on a 4-core i5 / 8 GB RAM laptop.

