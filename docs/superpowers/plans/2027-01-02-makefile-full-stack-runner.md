# Makefile and Full-Stack Compose Runner Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a root Makefile and extend Docker Compose so all NafaPass services, web, fake provider, gateway, and infrastructure can start and stop together from local images.

**Architecture:** Compose owns the full-stack service definitions and networking; the Makefile is a thin command wrapper with a preflight image check, service selection, and help text.

**Tech Stack:** GNU Make, Docker Compose, existing service Dockerfiles and images.

**Spec:** GitHub issue #111.

## Global Constraints

- `make up` uses local images only; never pulls or builds during `up`.
- `make up` checks every image referenced by the full stack first and exits non-zero without starting containers if any image is missing.
- `make down` stops and removes all app and infrastructure containers, including database, Redis, RabbitMQ, gateway, web, and fake provider.
- `make reset` also removes volumes.
- `make logs` supports optional `SERVICE=<name>`.
- `make restart` supports optional `SERVICE=<name>`.
- Do not edit existing applied migrations or service application logic.

## Review Focus

- Missing image preflight should not leave partial containers running.
- Compose services must use container-network hostnames, not localhost.
- Gateway upstream names and service internal ports must align.
- Fake provider callback URL and webhook secret must match Billing.
- Status output must show stopped containers as well as running ones.

---

### Task 1: Extend full-stack Docker Compose

**Files:**
- Modify: `infra/compose.yaml`

- [x] Add image references using local latest tags for six services, web, and fake provider.
- [x] Add services `identity`, `events`, `booking`, `billing`, `ticketing`, `notifications`, and `web`.
- [x] Wire container-network database, Redis, RabbitMQ, RPC, JWKS, callback, and fake provider URLs.
- [x] Ensure identity and billing listen on container port 8080 to match gateway upstreams.
- [x] Fix fake provider callback URL to Billing container and matching webhook secret.
- [x] Validate with `docker compose -f infra/compose.yaml config -q`.

### Task 2: Add root Makefile

**Files:**
- Create: `Makefile`

- [x] Add `help`, `up`, `down`, `reset`, `status`, `logs`, `restart`, `pull`, and `build`.
- [x] Implement `up` preflight: list every compose image, inspect local images, print missing images, exit 1 before starting anything.
- [x] Implement `up` with `--no-build --pull never`.
- [x] Implement `down` across all profiles and `reset` with volume removal.
- [x] Implement `status` showing all containers including stopped/missing services.
- [x] Implement `logs` and `restart` with optional `SERVICE`.
- [x] Implement `pull` for public/published images only, excluding local-only fake provider.
- [x] Implement `build` to build and tag all local latest images.
- [x] Verify `make help`, `make` config validation, and missing-image preflight failure with no containers started.

### Task 3: Update documentation

**Files:**
- Modify: `infra/README.md`
- Modify: `README.md`

- [x] Document Makefile commands and local image requirement.
- [x] Remove or correct stale profile documentation.
- [x] Document shutdown and reset behavior.

### Task 4: Gateway DNS resolver for full stack

**Files:**
- Modify: `infra/gateway/nginx.conf`

- [x] Add Docker embedded DNS resolver so lazy upstream names resolve at request time in compose network.
- [x] Restart gateway and verify API route through gateway returns 200.

### Task 5: Verification and smoke test

- [x] Run `make help`.
- [x] Run preflight failure test with a missing image tag; confirm non-zero exit and no stack containers started.
- [ ] Run `make build` if required to create/update local latest images. Blocked: Docker Desktop daemon stopped during the Rust build; no image rebuild completed.
- [x] Run `make up`, `make status`, `make logs SERVICE=booking`, `make restart SERVICE=booking` using existing local latest images.
- [x] Verify gateway health, web reachability, and API routes through gateway and web proxy (`/health`, identity/billing health returned 200).
- [x] Run `make down`; confirmed all stack containers removed. `make reset` verified by dry-run only to avoid deleting existing data.
- [ ] Commit in focused commits, push, create PR, wait for checks, merge when relevant checks pass.

### Task 6: Keep infra CI job infrastructure-only

**Files:**
- Modify: `.github/workflows/ci.yml`

- [x] Change infra job to start `postgres redis rabbitmq gateway` explicitly now that plain compose starts full stack.
