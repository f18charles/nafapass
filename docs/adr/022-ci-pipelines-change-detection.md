# ADR 022: CI pipelines with change detection and Python CI scripts

- Status: Accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

The M1 foundation requires GitHub Actions workflows and Python helper scripts in `tools/` that build, lint, and test only what changed in the monorepo. The monorepo has six services in three languages (Rust, Java, Go), shared contracts, and infrastructure. Running everything on every push wastes CI minutes and slows feedback.

## Decision

We will create:

1. **Python change detection script** (`tools/ci/detect_changes.py`) that:
   - Computes changed paths vs. `main` (or base branch).
   - Emits a JSON matrix of affected components: `services` (list), `contracts` (bool), `infra` (bool), `tools` (bool).
   - Uses `git diff --name-only` for PRs; for main-branch pushes, uses last commit.

2. **Python contract validation script** (`tools/ci/validate_contracts.py`) that:
   - Lints all OpenAPI specs with `spectral` (or validates structure if `spectral` not available).
   - Lints Protobuf with `buf lint`.
   - Validates JSON Schemas with `ajv` and sample payloads.
   - Exits non-zero on any failure.

3. **Python hygiene script** (`tools/ci/check_hygiene.py`) that:
   - Scans for committed secrets (`.env`, `*.key`, `*.pem`, `id_rsa*`).
   - Verifies `.env.example` exists per service.
   - Verifies required service files exist (`README.md`, `.env.example`, `Dockerfile`, `migrations/`).
   - Fails on violations.

4. **GitHub Actions workflows** (`.github/workflows/`):
   - `ci.yml` — main workflow; runs change detection first, then conditionally runs:
     - **Contract validation job** — triggers on `contracts/**` changes OR when change detection outputs `contracts=true`.
     - **Rust job** — triggers on `services/booking/**` or `services/ticketing/**` changes; runs `cargo test --workspace`, `cargo clippy --workspace`, `cargo fmt --check`; uses `Swatinem/rust-cache` for build caching.
     - **Java job** — triggers on `services/billing/**` or `services/identity/**` changes; runs `./mvnw verify` (unit + integration via Testcontainers); caches `~/.m2`.
     - **Go job** — triggers on `services/events/**` or `services/notifications/**` changes; runs `go test ./...`, `go vet ./...`, `gofmt -l .`; caches `~/go/pkg/mod`.
     - **Python job** — triggers on `tools/**` changes; runs `ruff`, `pytest` for CI scripts.
   - `contract-validation.yml` — standalone workflow for `contracts/**` changes (also callable).
   - All jobs use `docker compose -f infra/compose.yaml up` for integration tests (PostgreSQL, Redis, RabbitMQ).

5. **Docker Compose profile `ci`** — minimal infra for CI (PostgreSQL, Redis, RabbitMQ without gateway) to keep memory < 8 GB.

## Alternatives considered

- Run all language jobs unconditionally — rejected: CI time and cost too high; Rust builds are slow without cache.
- Use monorepo tools like Nx/Turborepo — rejected: overkill for 6 services; Python scripts are lightweight and transparent.
- Put change detection in shell within the workflow — rejected: Python is more maintainable for complex path logic and JSON matrix output.

## Consequences

- Positive: fast feedback (only changed services run); contracts always validated on change; Rust cache speeds repeated builds; CI stays within 8 GB RAM.
- Negative: change detection logic must be maintained; flaky integration tests in CI need retry logic.
- Follow-up: M1 scaffolding issues will add per-service `Dockerfile` and test commands; CI will be extended with lint/format checks per language.
