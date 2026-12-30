# AGENTS.md

## Project
event-booking-ms: an event ticketing platform. Learning project, built to production-grade standards. See `README.md`.

## Current phase
M0, design freeze. Documentation only: no application code until M1 is started. Update this section at each milestone.

## Read before changing anything
- `docs/adr/`: accepted decisions. Do not contradict one. Propose a new ADR instead.
- `docs/design/`: service design, tests and edge cases.
- `contracts/`: APIs and messages between services.

## Layout and languages
- `services/booking`, `services/ticketing`: Rust
- `services/billing`, `services/identity`: Java
- `services/events`, `services/notifications`: Go
- `tools/`: Python (CI, load tests, fake payment provider)
- `web/`: React + TypeScript, later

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
- Make small changes within one service where possible.
- Ask before adding a dependency, a service or infrastructure, or changing a contract.
- If something is unspecified, ask. Do not invent it.
- The developer has 8 GB of RAM: run only the services needed.
- Add tests for new behaviour, including failure cases.
- Done means tests and linters pass and docs are updated. Report what you ran and what you did not.
- Do not push or rewrite history without permission.

## Commands
Not yet defined. Add exact build, test, lint and run commands per service during M1.