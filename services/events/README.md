# Events Service

Go service that owns event drafts, ticket types, gate staff assignments and the event
lifecycle. It publishes `event.published`, `event.updated`, `event.cancelled` and
`event.completed` through the outbox.

## Run locally

```bash
docker compose -f infra/compose.yaml up -d postgres rabbitmq

cp services/events/.env.example services/events/.env
cd services/events
set -a && . ./.env && set +a
go run ./cmd/server
```

The service listens on `EVENTS_HTTP_ADDR` (default `0.0.0.0:8080`) and exposes:

- `GET /health/live`
- `GET /health/ready` (checks PostgreSQL and RabbitMQ)
- `GET /metrics`

## Build, test, lint

```bash
cd services/events
go test ./...
go vet ./...
gofmt -l .
```

Integration tests expect PostgreSQL and RabbitMQ on localhost
(`docker compose -f infra/compose.yaml up -d postgres rabbitmq`).
