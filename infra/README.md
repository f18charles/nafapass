# Local Infrastructure (Docker Compose)

Bring up all services for local development:

```bash
docker compose -f infra/compose.yaml up
```

## Profiles

- `infra-only` – starts only PostgreSQL, Redis, RabbitMQ and the NGINX gateway (no service containers). Useful for DB schema exploration or RabbitMQ UI inspection.
- `m3-thin-path` – starts the thin‑path services (Events, Booking, Ticketing) along with infra. Useful for integration tests that only need the core flow.

Example:

```bash
# Bring up infra only
docker compose -f infra/compose.yaml --profile infra-only up

# Bring up infra + M3 thin path
docker compose -f infra/compose.yaml --profile infra-only --profile m3-thin-path up
```

## Stop and reset

```bash
docker compose -f infra/compose.yaml down -v   # removes volumes (drops data)
```

Infrastructure ports (PostgreSQL, Redis, RabbitMQ) are bound to `127.0.0.1` only.
PostgreSQL uses password authentication; the local development password is `postgres`.

## Connection strings (no real secrets)

| Service | Host | Port | Default user | Default DB |
|---|---|---|---|---|
| PostgreSQL | localhost | 5432 | postgres / postgres (scram auth) | nafapass |
| Redis | localhost | 6379 | guest | — |
| RabbitMQ | localhost | 15672 | guest / guest (management UI) | — |
| NGINX gateway | localhost | 8080 | — | — |

## Verification

```bash
# Check all containers are healthy
docker compose -f infra/compose.yaml ps

# Verify schemas and isolated users (run from the repo root)
docker exec -i -e PGPASSWORD=postgres nafapass-postgres psql -U postgres < infra/initdb.d/01-schemas.sql

# Verify cross-schema read is denied
# (run as postgres superuser):
#   docker exec -e PGPASSWORD=postgres nafapass-postgres psql -U postgres -d nafapass \
#     -c "SET ROLE events_user; SELECT count(*) FROM identity.users;" -- should error with permission denied

# Check RabbitMQ management UI at http://localhost:15672/guest/guest
# Check NGINX gateway health at http://localhost:8080/health
```

## Init scripts

- `infra/initdb.d/01-schemas.sql` – creates 6 schemas + 6 isolated users; run once after first `up`.
- `infra/rabbitmq/setup.sh` – declares exchanges, DLQ, priority queues; run once after `up`.
