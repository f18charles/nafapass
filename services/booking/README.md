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

`HOLDER_ID_ENCRYPTION_KEY` must be 64 hex characters (32 bytes). Holder ID documents
are stored as AES-256-GCM ciphertext plus a keyed HMAC-SHA256 hash used for per-person
hold limits; plaintext IDs are not stored in PostgreSQL or Redis.

Consumer failures retry with exponential backoff up to `RABBITMQ_MAX_ATTEMPTS` (default 5)
and then move to the dead-letter queue at `RABBITMQ_DLQ_QUEUE` (default `.booking.dlq`).
Malformed messages are dead-lettered immediately.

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
