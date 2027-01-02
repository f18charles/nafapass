# AGENTS.md

## Project
event-booking-ms: an event ticketing platform. Learning project, built to production-grade standards. See `README.md`.

## Current phase
M7, Frontend: React and TypeScript app in `web/` for buyers, organisers, gate staff
and admins, working against real services. See `frontend_spec.md`.
Update this section at each milestone.

## Read before changing anything
- `docs/adr/`: accepted decisions. Do not contradict one. Propose a new ADR instead.
- `docs/design/`: service design, tests and edge cases.
- `contracts/`: APIs and messages between services.

## Layout and languages
- `services/booking`, `services/ticketing`: Rust
- `services/billing`, `services/identity`: Java
- `services/events`, `services/notifications`: Go
- `tools/`: Python (CI, load tests, fake payment provider)
- `web/`: React + TypeScript, Vite, Tailwind CSS v4, Vitest, Playwright

## Rules
- A service reads and writes only its own database schema. No cross-service foreign keys or imports.
- Change the contract first, then the code.
- Never edit an applied migration. Add a new one.
- Money is an integer in cents. Store times in UTC.
- Publish through the outbox. Consumers must tolerate repeated and out-of-order messages.
- Requests that create or charge something need an idempotency key.
- Booking must never oversell. A ticket admits only once.
- No secrets or real personal data in code, tests or logs.

## How to work
- Commit changes and new files immediately after you make them. Keep commits focused with Conventional Commits.
- Make small changes within one service where possible.
- Ask before adding a dependency, a service or infrastructure, or changing a contract.
- If something is unspecified, ask. Do not invent it.
- The developer has 8 GB of RAM: run only the services needed.
- Add tests for new behaviour, including failure cases.
- Done means tests and linters pass and docs are updated. Report what you ran and what you did not.
- Do not push or rewrite history without permission.
- For large changes, draft an issue first and confirm it with the developer, then post it to GitHub before implementation. After confirmation, create a tasklist and follow it strictly. If a serious unexpected item appears, pause implementation and ask whether the new change is approved. If the item is small, add it to the end of the tasklist and implement it last.
- When implementation is complete, make focused commits, push the branch, create a pull request, and wait for checks. Merge only when all checks pass; skip irrelevant checks.

## Commands
Infrastructure (run only what you need):

```bash
docker compose -f infra/compose.yaml up -d postgres redis rabbitmq
docker compose -f infra/compose.yaml down
```

Booking service (`services/booking/`):

```bash
cargo build
cargo test --workspace
cargo clippy --workspace -- -D warnings
cargo fmt --check
cargo run
```

Ticketing service (`services/ticketing/`):

```bash
cargo build
cargo test --workspace
cargo clippy --workspace -- -D warnings
cargo fmt --check
cargo run
```

Events service (`services/events/`):

```bash
go test ./...
go vet ./...
gofmt -l .
go run ./cmd/server
```

Identity service (`services/identity/`):

```bash
./mvnw -q -DskipTests compile
./mvnw verify
./mvnw -q -DskipTests package
./mvnw spring-boot:run
```

Billing service (`services/billing/`):

```bash
./mvnw -q -DskipTests compile
./mvnw verify
./mvnw -q -DskipTests package
./mvnw spring-boot:run
```

Notifications service (`services/notifications/`):

```bash
go build ./...
go test ./...
go vet ./...
gofmt -l .
go run ./cmd/worker
```

Frontend app (`web/`):

```bash
npm install
npm run dev
npm run generate:api
npm run lint
npm run typecheck
npm test
npm run build
```

Platform tests (`tests/`, runs all services locally):

```bash
python -m pytest tests -q
python -m ruff check tests tools/load_tests tools/fake_payment_provider
cd tools && python -m load_tests --scenario all
```

Integration tests expect PostgreSQL, Redis, and RabbitMQ on localhost.
Billing tests need PostgreSQL, RabbitMQ, and Python 3 for `tools/fake_payment_provider`;
tests spawn the fake provider on a free port. Notifications tests need PostgreSQL and
RabbitMQ and use in-process fake email/SMS adapters. Events tests need PostgreSQL and
RabbitMQ; Ticketing tests need PostgreSQL and RabbitMQ; Booking tests need PostgreSQL,
Redis, and RabbitMQ. Platform E2E tests build or reuse service artifacts, start all
services on local ports, and reset schemas/data between cases.