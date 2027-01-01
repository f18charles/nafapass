# Billing Service

Java service that owns invoices, payments, refunds, deposits and payouts in schema
`billing`. It publishes through the outbox and consumes Booking/Events messages through
the inbox.

## Run locally

```bash
docker compose -f infra/compose.yaml up -d postgres rabbitmq
docker compose -f infra/compose.yaml --profile tools up -d fake-payment-provider

cp services/billing/.env.example services/billing/.env
cd services/billing
set -a && . ./.env && set +a
./mvnw spring-boot:run
```

The service listens on `BILLING_HTTP_PORT` (default `8083`) and exposes:

- `GET /health/live` and `/api/v1/billing/health/live`
- `GET /health/ready` and `/api/v1/billing/health/ready` (checks PostgreSQL and RabbitMQ)
- `GET /metrics` and `/api/v1/billing/metrics`
- `GET /api/v1/billing/invoices/{invoice_id}` (signed link token or admin session)
- `GET /api/v1/billing/payment-providers` (configured providers only)
- `POST /api/v1/billing/payments` (bearer token required)
- `GET /api/v1/billing/payments/{payment_id}` (payment owner or admin bearer token required)
- `POST /api/v1/billing/callbacks/{provider}` (provider signature verification)
- Admin-only `POST /api/v1/billing/refunds` and `GET /api/v1/billing/refunds/admin`
- Session-authenticated `POST /api/v1/billing/deposits` and
  `GET /api/v1/billing/deposits?event_id=...`
- Admin-only `GET /api/v1/billing/payouts`, `GET /api/v1/billing/payouts/{payout_id}`, and
  `POST /api/v1/billing/payouts/{payout_id}/approve`
- Direct internal-only `POST /internal/rpc/check-deposit-cleared`

Invoice signed links use lowercase hex HMAC-SHA256 over the invoice UUID string with
`BILLING_INVOICE_LINK_HMAC_SECRET`. The `/api/v1/*/internal/rpc/...` aliases are removed;
internal RPC is only on root `/internal/rpc/...` and blocked at the gateway.

M5 decisions are recorded in `contracts/README.md` and ADR 025. Key rules:

- Invoice snapshots are immutable and rendered on demand from `templates/invoice_v1.html`.
- Provider timeouts leave payments `pending` with a client-generated provider reference so
  reconciliation can query them; callbacks are verified, stored once, and early callbacks are
  matched after payment persistence.
- Confirmed failures mark the payment `failed` and remain queryable; the invoice stays open
  so a buyer can retry while the order is valid. Unconfigured providers are hidden and rejected.
- Consumer failures retry with exponential backoff up to `BILLING_CONSUMER_MAX_ATTEMPTS`
  (default 5) and then move to `RABBITMQ_DLQ_QUEUE` (default `.billing.dlq`).
- Deposit state maps to `cleared=true` only for `held` without open organiser shortfall.
- Refunds reserve against the paid amount, retry with backoff, then move to `needs_admin`.
- Payouts require `event.completed` and admin approval; open refunds block approval;
  cancellation after approval or payment is blocked.
- Admin endpoints require a session JWT with `admin: true`.
- Payment reads require the payer identity recorded at creation (`owner_kind` and
  `owner_subject`) or an admin session. Session payments record the user ID; guest payments
  record the canonical phone subject.

Flyway migrations live in `migrations/`. Override the directory with `MIGRATIONS_DIR`.

## Build, test, lint

```bash
cd services/billing
./mvnw verify
```

Integration tests expect PostgreSQL and RabbitMQ on localhost. Provider contract tests
and integration tests spawn `tools/fake_payment_provider` on a free port with Python 3.
Unit tests require no I/O. The suite covers callbacks, reconciliation, concurrency,
refund retries, cancellation settlement, deposit arithmetic/RPC, and payout approval.

Run contracts and hygiene checks from the repository root:

```bash
python tools/ci/validate_contracts.py
python tools/ci/check_hygiene.py
```
