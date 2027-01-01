# Contributing to NafaPass

Thanks for considering a contribution. NafaPass is a learning project built to production-grade standards: contract-first APIs, isolated service data, tests with new behaviour, and small scoped changes.

## Before you start

Read these first:

- [`AGENTS.md`](AGENTS.md) — project rules, service commands, and working agreements.
- [`docs/adr/`](docs/adr/README.md) — accepted architecture decisions. Do not contradict an accepted ADR; propose a new ADR instead.
- [`docs/design/`](docs/design/00-overview.md) — service designs, flows, and edge cases.
- [`contracts/README.md`](contracts/README.md) — API, RPC, message, error, money, and permission conventions.
- [`frontend_spec.md`](frontend_spec.md) — frontend design rules, routes, and quality bar.

For a large change or a new feature, open an issue first or describe the plan before writing code. If something is unspecified or ambiguous, ask rather than inventing an endpoint, error code, permission rule, or UI behaviour.

## Development workflow

1. Create a branch from `main` with a clear name, such as `feat/event-search` or `fix/booking-expiry`.
2. Change the contract first when the change affects an API or message boundary.
3. Keep changes small and scoped to one service or area where possible.
4. Add or update tests for new behaviour, including failure cases.
5. Run the relevant checks before opening a pull request.
6. Open a pull request against `main` with a Conventional Commit title and `Closes #N` in the body when it resolves an issue.
7. Merge only when CI is green. Do not force-push or rewrite shared history.

Ask before adding a dependency, a new service, new infrastructure, or changing an existing contract.

## Contracts and data rules

- Contract changes go in `contracts/` and must pass validation.
- A service reads and writes only its own database schema. Never add cross-service foreign keys or imports.
- Never edit an applied migration. Add a new migration.
- Money is an integer in cents. Store times in UTC; display them in Africa/Nairobi where relevant.
- Publish through the outbox. Consumers must tolerate repeated and out-of-order messages.
- Requests that create or charge something require an idempotency key.
- Booking must never oversell. A ticket admits only once.
- Only the server issues ticket codes. Guest ticket links are signed and expire.
- Services enforce permissions; hidden UI is not protection.
- No secrets or real personal data in code, tests, or logs.

## Code style

- Follow the existing package, naming, and layering conventions in the area you touch.
- Rust: `cargo fmt --check` and `cargo clippy --workspace -- -D warnings`.
- Go: `gofmt -l .` must be empty, plus `go vet ./...`.
- Java: use the Maven wrapper and keep existing Spring conventions.
- Frontend: strict TypeScript, Tailwind tokens from `frontend_spec.md`, no raw hex values in components, and no access tokens in `localStorage`, URLs, or logs.
- Use Conventional Commits, for example `feat(booking): enforce per-ID limit` or `docs: update contribution guide`.

## Running checks

See the test command list in [`README.md`](README.md#testing-and-checks). Run only the services and infrastructure you need; the target machine has 8 GB RAM.

Common checks:

```bash
docker compose -f infra/compose.yaml up -d postgres redis rabbitmq

cd services/booking && cargo test --workspace
cd services/ticketing && cargo test --workspace
cd services/events && go test ./... && go vet ./...

cd web
npm run lint
npm run typecheck
npm test
npm run build

python tools/ci/validate_contracts.py
```

Report what you ran and what you could not run.

## Pull requests and issues

- Keep pull requests focused. Include tests, contract updates, and docs changes needed by the change.
- Describe what changed, why, and how you verified it.
- Link the issue with `Closes #N` when applicable.
- For bug reports, include steps to reproduce, expected behaviour, actual behaviour, and relevant logs with secrets and personal data removed.
- For security issues, do not open a public issue with exploit details; contact the maintainer privately.

## License

By contributing, you agree that your contributions are licensed under the [MIT License](LICENSE).
