# Ticketing Service

Rust service that issues tickets, renders versioned HTML ticket documents, and admits
each ticket once with an atomic online-only check-in.

## Run locally

```bash
docker compose -f infra/compose.yaml up -d postgres rabbitmq

cp services/ticketing/.env.example services/ticketing/.env
cd services/ticketing
cargo run
```

The service listens on `TICKETING_HTTP_ADDR` (default `0.0.0.0:8080`) and exposes:

- `GET /health/live`
- `GET /health/ready` (checks PostgreSQL and RabbitMQ)
- `GET /metrics`

Consumer failures retry with exponential backoff up to `RABBITMQ_MAX_ATTEMPTS` (default 5)
and then move to the dead-letter queue at `RABBITMQ_DLQ_QUEUE` (default `.ticketing.dlq`).
Malformed messages are dead-lettered immediately.

## Build, test, lint

```bash
cd services/ticketing
cargo build
cargo test --workspace
cargo clippy --workspace -- -D warnings
cargo fmt --check
```

Integration tests need PostgreSQL and RabbitMQ on localhost
(`docker compose -f infra/compose.yaml up -d postgres rabbitmq`).
