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
- `POST /internal/rpc/check-deposit-cleared`

Flyway migrations live in `migrations/`. Override the directory with `MIGRATIONS_DIR`.

## Build, test, lint

```bash
cd services/billing
./mvnw verify
```

Integration tests expect PostgreSQL and RabbitMQ on localhost. Provider contract tests
spawn `tools/fake_payment_provider` on a free port with Python 3.
