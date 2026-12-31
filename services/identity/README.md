# Identity Service

Java service that owns users, organisations, organisation memberships, sessions and
one-time verification codes. It publishes `message.requested` through the outbox.

## Run locally

```bash
docker compose -f infra/compose.yaml up -d postgres redis rabbitmq

cp services/identity/.env.example services/identity/.env
cd services/identity
set -a && . ./.env && set +a
./mvnw spring-boot:run
```

The service listens on `IDENTITY_HTTP_PORT` (default `8082`) and exposes:

- `GET /health/live` and `/api/v1/identity/health/live`
- `GET /health/ready` and `/api/v1/identity/health/ready` (checks PostgreSQL, Redis, RabbitMQ)
- `GET /metrics` and `/api/v1/identity/metrics`
- `GET /api/v1/identity/.well-known/jwks.json`

Flyway migrations live in `migrations/` so the repository hygiene check finds them.
Override the directory with `MIGRATIONS_DIR` if needed.

## Build, test, lint

```bash
cd services/identity
./mvnw verify
```

Integration tests expect PostgreSQL, Redis and RabbitMQ on localhost
(`docker compose -f infra/compose.yaml up -d postgres redis rabbitmq`).
