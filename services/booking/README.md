# Booking Service

Rust service that holds seats in Redis and turns live holds into orders in PostgreSQL.
It never oversells: Redis holds are atomic, and the final sale uses a conditional
`sold + qty <= capacity` update in PostgreSQL.

## Run locally

```bash
# Infrastructure (PostgreSQL, Redis, RabbitMQ)
docker compose -f infra/compose.yaml up -d postgres redis rabbitmq

# Booking service
cp services/booking/.env.example services/booking/.env
cd services/booking
cargo run
```

The service listens on `BOOKING_HTTP_ADDR` (default `0.0.0.0:8080`) and exposes:

- `GET /health/live`
- `GET /health/ready` (checks PostgreSQL, Redis, RabbitMQ)
- `GET /metrics`

## Build, test, lint

```bash
cd services/booking
cargo build
cargo test --workspace
cargo clippy --workspace -- -D warnings
cargo fmt --check
```

Integration tests need PostgreSQL, Redis, and RabbitMQ on localhost
(`docker compose -f infra/compose.yaml up -d postgres redis rabbitmq`).
