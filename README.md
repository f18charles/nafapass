# NafaPass

NafaPass is an event ticketing platform. Organisers create events and ticket types, buyers book free or paid tickets, gate staff admit each ticket once, and platform admins approve organisers, handle refunds, and release payouts.

It is a learning project built to production-grade standards: contract-first APIs, separate service databases, idempotent money operations, outbox messaging, automated tests, and a real browser frontend.

**Status:** Backend services through M6 Notifications and the M7 frontend are implemented. Contract tests, platform E2E flows, load/concurrency tests, and CI are in place. M8 Hardening and load testing is the next planned milestone. Real M-Pesa integration is still a stub; paid flows use the fake payment provider.

## Who uses it

- **Buyers** browse published events, pick ticket types and quantities, verify their phone and ID, pay or book free tickets, and reopen or print ticket stubs. Guests use signed links; account holders can sign in and see order history.
- **Organisers** create draft events and ticket types, set the per-ID ticket limit, pay a refundable deposit for paid events, publish and monitor events, assign or remove gate staff, view sales and check-ins, and cancel events.
- **Gate staff** see assigned events, scan ticket QR codes or type the code, and get full-screen admitted, already used, not valid, or could not check results.
- **Platform admins** approve or reject organisers, retry failed refunds, and approve payouts.

## Architecture

The repository contains six backend services, a shared contract set, a React frontend, and platform tooling.

| Part | Language / stack | Responsibility |
|---|---|---|
| `services/booking` | Rust, Axum, SQLx | Redis seat holds, per-ID limits, checkout, order status, order history |
| `services/ticketing` | Rust, Axum, SQLx | Ticket issuance with server-generated codes, template rendering, atomic check-in, gate events |
| `services/billing` | Java, Spring Boot, JPA | Invoices, payments, provider callbacks, refunds, deposits, payouts, organiser money view |
| `services/identity` | Java, Spring Boot, JPA | Accounts, sessions, JWT/JWKS, guest phone OTP, organisations, admin organiser queues |
| `services/events` | Go | Event drafts, publishing, cancellation, ticket types, staff assignment, organiser stats |
| `services/notifications` | Go | Email/SMS dispatch, templates, retries, DLQ, throttling, redacted delivery status |
| `web/` | React, TypeScript, Vite, Tailwind CSS v4 | Buyer, organiser, gate, and admin browser app |
| `contracts/` | OpenAPI, Protobuf, JSON Schema | Shared HTTP APIs, internal RPC adapters, event messages |
| `infra/` | Docker Compose, nginx | PostgreSQL, Redis, RabbitMQ, local gateway |
| `tools/` | Python, Node tools | CI checks, load tests, fake payment provider |
| `tests/` | Python, pytest | Contract, thin-path, full-flow, resilience, security, load tests |
| `docs/` | Markdown | ADRs, design documents, plans |

PostgreSQL is the source of truth. Redis stores live holds. RabbitMQ carries event messages through the outbox/inbox pattern. Each service owns one database schema and never reads another service's tables. Kafka and ClickHouse remain later options.

The gateway exposes services under `/api/v1/{service}/` on port `8080`. Internal RPC adapters are reachable only on root paths inside the service network, not through the gateway.

## Repository layout

```text
contracts/
  http/        one OpenAPI 3.1 file per service
  rpc/         Protobuf contracts and local HTTP JSON adapters
  events/      versioned JSON schemas for async messages
docs/
  adr/         accepted architecture decisions
  design/      service flows, edge cases, and test rules
  superpowers/ implementation plans
services/      identity, events, booking, billing, ticketing, notifications
infra/         compose.yaml, gateway config, schema setup
tools/         CI scripts, load tests, fake payment provider
tests/         platform contract and E2E tests
web/           React + TypeScript frontend
```

## Requirements

- Docker with Compose
- Rust toolchain
- Go 1.22+
- Java 21+ and the service Maven wrappers
- Node.js 22+ and npm for `web/`
- Python 3.12+ with `tools/requirements.txt` for platform and CI scripts

The developer machine target is 8 GB RAM. Run only the services and infrastructure needed for the task.

## Quick start

### Full stack with Makefile

Run the complete stack from local images for user testing:

```bash
make build   # build local NafaPass images tagged latest
make up      # check images first, then start full stack
make status  # show container state, health, and ports
make logs    # follow all logs
make logs SERVICE=booking
make restart SERVICE=booking
make down    # stop and remove all containers, including database, Redis, RabbitMQ
make reset   # also remove volumes
```

`make up` checks every image referenced by the stack first. If any image is missing, it lists them and exits without starting containers. Published images can be refreshed with `make pull`; fake payment provider is built locally with `make build`.

Web runs at `http://localhost:3000` and the API gateway at `http://localhost:8080`. See [`infra/README.md`](infra/README.md) for all commands and ports.

Infrastructure-only start:

```bash
docker compose -f infra/compose.yaml up -d postgres redis rabbitmq
```

Local host-run services bind to:

| Service | Port |
|---|---|
| Booking | 8081 |
| Identity | 8082 |
| Billing | 8083 |
| Events | 8084 |
| Ticketing | 8085 |
| Notifications | 8086 |
| Gateway | 8080 |
| Fake payment provider | 8091 |
| Web dev server | 5173 |

Start a service from its directory:

```bash
# Booking
cd services/booking && cargo run

# Ticketing
cd services/ticketing && cargo run

# Events
cd services/events && go run ./cmd/server

# Identity
cd services/identity && ./mvnw spring-boot:run

# Billing
cd services/billing && ./mvnw spring-boot:run

# Notifications
cd services/notifications && go run ./cmd/worker
```

Each service has a `.env.example` with required settings. Integration tests expect PostgreSQL, Redis, and RabbitMQ on localhost. Billing tests also need Python 3 for `tools/fake_payment_provider`.

## Frontend

The app lives in `web/` and is described in detail in [`frontend_spec.md`](frontend_spec.md) and [`web/README.md`](web/README.md).

```bash
cd web
npm install
npm run generate:api
npm run dev
```

The dev server runs on `http://localhost:5173` and proxies `/api` to the gateway on `http://localhost:8080` by default. Copy `web/.env.example` to `web/.env.local` to change the proxy target, enable mock mode, enable the fake payment option, or configure local HTTPS certificates.

Main routes:

| Area | Routes |
|---|---|
| Buyer | `/`, `/events/:id`, `/checkout/details`, `/checkout/pay`, `/tickets/:orderId` |
| Account | `/sign-in`, `/register`, `/reset`, `/account/orders` |
| Organiser | `/organise`, `/organise/events/new`, `/organise/events/:id`, `/organise/events/:id/staff`, `/organise/events/:id/money` |
| Gate staff | `/gate`, `/gate/:eventId` |
| Admin | `/admin/organisers`, `/admin/refunds`, `/admin/payouts` |

Frontend implementation notes:

- Tailwind CSS v4 tokens and shared components follow `frontend_spec.md`; components use token classes, not raw hex values.
- TypeScript types are generated from `contracts/http/*.yaml` with `openapi-typescript`.
- TanStack Query handles server state; React Hook Form handles forms; `qrcode.react` renders ticket QR codes; `@zxing/browser` handles camera scanning.
- Organiser, gate, and admin screens are loaded as separate lazy chunks.
- Tokens and ID numbers are not stored in URLs, logs, or `localStorage`. Tokens use session storage; signed guest links carry signed tokens.
- Unit/component tests use Vitest and Testing Library. Playwright config and a free booking-to-gate E2E spec live under `web/e2e/`.
- Phone camera access in gate scanning needs HTTPS. `web/README.md` documents the mkcert-based local HTTPS setup.

## Configuration

Each backend service has its own `.env.example`. Copy it to `.env` or export the variables in your shell. Never commit secrets or real personal data.

Common frontend settings (`web/.env.example` → `web/.env.local`):

| Variable | Purpose | Default |
|---|---|---|
| `VITE_API_PROXY_TARGET` | Gateway target for the Vite `/api` proxy | `http://localhost:8080` |
| `VITE_USE_MOCKS` | Serve in-browser mock data instead of backend calls | `false` |
| `VITE_ENABLE_FAKE_PAYMENT` | Show the fake payment provider option in checkout/deposit forms | `false` |
| `VITE_HTTPS_CERT_FILE` | Certificate path for local HTTPS on a phone | unset |
| `VITE_HTTPS_KEY_FILE` | Private key path for local HTTPS on a phone | unset |

Service settings cover database URLs, schema credentials, Redis/RabbitMQ URLs, JWT/JWKS verification, callback URLs, and provider secrets. Identity, Billing, Events, Booking, Ticketing, and Notifications `.env.example` files document the required keys. Integration tests spawn the fake payment provider on a free port and expect PostgreSQL, Redis, and RabbitMQ on localhost.

## Troubleshooting

- **Service cannot connect to infrastructure:** check `docker compose -f infra/compose.yaml ps` and wait for container health. Start only the containers you need.
- **Port already in use:** service ports are listed in the Quick start table; stop the conflicting process or change the service `*_HTTP_ADDR`/`*_HTTP_PORT`.
- **Booking tests fail on Redis or holds:** clear the test Redis DB or restart the Redis container; stale holds block reuse of the test database.
- **Frontend shows network or 404 errors:** confirm the gateway is running on `http://localhost:8080`, or set `VITE_USE_MOCKS=true` in `web/.env.local` for mock mode.
- **Frontend API types look stale:** run `cd web && npm run generate:api`.
- **Gate camera does not start:** camera access needs HTTPS or localhost. Follow the local HTTPS steps in [`web/README.md`](web/README.md), and allow camera permission in `/gate/:eventId`.
- **Paid checkout cannot start M-Pesa or card:** the real M-Pesa provider is still a stub. Enable `VITE_ENABLE_FAKE_PAYMENT=true` and use the test payment option with the fake provider.
- **Playwright cannot find a browser:** install browsers with `cd web && npx playwright install chromium`, then run `npm run test:e2e`.

## Contracts

All service boundaries are defined in `contracts/` before implementation.

- `contracts/http/*.yaml` — public OpenAPI 3.1 APIs for identity, events, booking, billing, ticketing, notifications.
- `contracts/rpc/*.proto` — internal service RPC contracts, currently exposed as proto3-JSON HTTP adapters on root paths.
- `contracts/events/*.json` — versioned JSON Schemas for RabbitMQ messages.
- `contracts/README.md` — standard headers, error envelope, auth and permission rules, money and deposit rules, notification semantics, and M7 API additions.

Rules:

- Change the contract first, then the code.
- Every request carries `X-Request-Id`; creating or charging requests also carry `Idempotency-Key`.
- Errors use `{ "code", "message", "request_id" }`.
- Money is an integer in cents; times are UTC; display times use Africa/Nairobi.
- Services enforce permissions; hiding UI is not protection.

## Testing and checks

Backend services:

```bash
# Booking
cd services/booking
cargo test --workspace
cargo clippy --workspace -- -D warnings
cargo fmt --check

# Ticketing
cd services/ticketing
cargo test --workspace
cargo clippy --workspace -- -D warnings
cargo fmt --check

# Events
cd services/events
go test ./...
go vet ./...
gofmt -l .

# Identity or Billing
cd services/identity   # or services/billing
./mvnw verify

# Notifications
cd services/notifications
go test ./...
go vet ./...
gofmt -l .
```

Frontend:

```bash
cd web
npm run lint
npm run typecheck
npm test
npm run build
```

Platform and contract checks:

```bash
python tools/ci/validate_contracts.py
python -m pytest tests -q
python -m ruff check tests tools/load_tests tools/fake_payment_provider
cd tools && python -m load_tests --scenario all
```

CI change detection runs affected service tests, contract validation, and frontend checks. Contract validation uses Spectral for OpenAPI, buf for Protobuf, and ajv for JSON event schemas.

## Decisions and conventions

Architecture decisions are in [`docs/adr/`](docs/adr/README.md). Service design notes and edge cases are in [`docs/design/`](docs/design/00-overview.md). Project working rules are in [`AGENTS.md`](AGENTS.md) and frontend rules are in [`frontend_spec.md`](frontend_spec.md).

Key rules:

- A service reads and writes only its own schema.
- Never edit an applied migration; add a new one.
- Publish through the outbox; consumers tolerate repeated and out-of-order messages.
- Requests that create or charge something require an idempotency key.
- Booking never oversells. A ticket admits only once.
- Only the server issues ticket codes. Guest ticket links are signed and expire.
- No secrets or real personal data in code, tests, or logs.
- Commits use Conventional Commits. Do not push or rewrite shared history without permission.

## Contributing

Contributions are welcome. Read [`CONTRIBUTING.md`](CONTRIBUTING.md) for branching, commit, contract-first, testing, and pull request expectations. In short: keep changes focused, add tests with behaviour changes, run the relevant checks, and ask before adding dependencies or changing contracts.

## License

NafaPass is released under the [MIT License](LICENSE).

