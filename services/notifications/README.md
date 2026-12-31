# Notifications Service

Go worker that dispatches email and SMS notifications from RabbitMQ into its own
PostgreSQL `notifications` schema. It owns deliveries, recipient links, inbox dedup,
retry state, and DLQ routing.

## Run locally

```bash
docker compose -f infra/compose.yaml up -d postgres rabbitmq

cp services/notifications/.env.example services/notifications/.env
cd services/notifications
set -a && . ./.env && set +a
go run ./cmd/worker
```

The service listens on `NOTIFICATIONS_HTTP_ADDR` (default `0.0.0.0:8080`) and exposes:

- `GET /health/live` and `GET /api/v1/notifications/health/live`
- `GET /health/ready` and `GET /api/v1/notifications/health/ready`
- `GET /metrics` and `GET /api/v1/notifications/metrics`
- `GET /api/v1/notifications/deliveries/{delivery_id}` (redacted status)

## Build, test, lint

```bash
cd services/notifications
go build ./...
go test ./...
go vet ./...
gofmt -l .
```

Integration tests expect PostgreSQL and RabbitMQ on localhost
(`docker compose -f infra/compose.yaml up -d postgres rabbitmq`). Email and SMS
providers are in-process fakes; no extra service is required.

## Behaviour

- Consumes `message.requested`, `event.*`, `tickets.issued`, and `refund.completed`.
- Deduplicates by message id in `inbox`; duplicates are ignored and counted.
- Expired `message.requested` messages are recorded as `expired` and never sent.
- Temporary failures retry with exponential backoff; permanent failures and exhausted
  retries move to `dlq` and publish redacted metadata to RabbitMQ DLQ.
- Priority deliveries (`guest_otp`, `email_verification`, `password_reset`) are
  dispatched before bulk event mail. Bulk delivery rate is throttled.
- Email bounce results are recorded on the delivery; no provider callback endpoint is
  added in M6.
- Logs never include OTP codes, single-use links, full recipient addresses, or payloads.
