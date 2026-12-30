# ADR 019: Local infrastructure and service scaffolding conventions

- Status: Accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

The M0 design freeze requires that all infrastructure needed for M1 foundation (Docker Compose, local PostgreSQL schemas, Redis, RabbitMQ, API gateway routes) be documented and concrete before any service code is written. The acceptance criteria for Issue #6 mandate that `docker compose -f infra/compose.yaml up` brings up all required dependencies with healthy checks, that 6 isolated PostgreSQL schemas and users exist with no cross-schema privileges, and that RabbitMQ topology (exchanges, DLQ, priority queues) is declared.

## Decision

We will create a shared `infra/` directory at the monorepo root with the following:

1. **`infra/compose.yaml`** — Docker Compose orchestrating PostgreSQL, Redis, RabbitMQ, and an NGINX reverse proxy/gateway. Profiles allow bringing up just `infra` or just the M3 thin path (Events → Booking → Ticketing) within 8 GB RAM.

2. **`infra/initdb.d/01-schemas.sql`** — One `CREATE SCHEMA` and `CREATE USER` statement per service (`identity`, `events`, `booking`, `billing`, `ticketing`, `notifications`). Each user gets only its own schema privileges (`USAGE`, `CREATE`, `SELECT`, `INSERT`, `UPDATE`, `DELETE` on its own schema, `NULL` on all others). A `psql` command verifies cross-schema read fails with "permission denied".

3. **`infra/rabbitmq/setup.sh`** — declares the exchange/queue/topology needed: a default exchange, a `events` exchange (topic), a `booking` exchange, a `notifications` priority exchange with a DLQ and dead-letter route, and a `management` UI port. A `rabbitmq-plugins` list enables priority queue support.

4. **`infra/gateway/nginx.conf`** — NGINX server block that forwards requests to the six services based on path prefixes (`/api/identity/`, `/api/events/`, etc.) and adds a `request-id` header from the incoming `X-Request-Id` or generates a UUID.

5. **`infra/README.md`** — documents `docker compose -f infra/compose.yaml up`, `docker compose -f infra/compose.yaml down`, `docker compose -f infra/compose.yaml exec postgres psql`, how to reset schemas, connection strings (no real secrets), and how to bring up profiles (`infra-only` vs `m3-thin-path`).

## Alternatives considered

- Use `docker-compose` v2 `profiles` with `depends_on` — selected because it satisfies the "profiles allow bringing up just infra or just the M3 thin path" criterion without needing Kubernetes.
- Place schema init inside Docker entrypoint scripts only — rejected: separate `.sql` files are easier to version-control and review independently of service code.
- Use a separate `alembic`-style migration runner for schema setup — rejected: the M0 scope is local Docker Compose; adding a migration runner adds unnecessary complexity for the foundation milestone.

## Consequences

- Positive: developers can run `docker compose up` on a 4‑core i5 laptop with 8 GB RAM; schema isolation prevents accidental cross-service data reads; RabbitMQ priority/DLQ topology is explicit and testable; gateway routes provide a single entry point and propagate `request-id`.
- Negative: the `infra/` directory adds ~30 new files to the repo; NGINX config must be kept in sync if services add new path prefixes; the `infra-only` profile still starts 4 containers (PostgreSQL, Redis, RabbitMQ, NGINX).
- Follow-up: M1 will add service Dockerfiles and CI pipelines that invoke `docker compose`; M2 will add the Booking core overselling protection; contracts (Issue #7) will import the gateway routes and schema definitions.
