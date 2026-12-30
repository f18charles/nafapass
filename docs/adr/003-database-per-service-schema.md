# 003: Service-owned data on shared infrastructure

- Status: Accepted
- Date: 2026-12-30

## Context

Services should be able to change independently, while development runs on limited hardware (4-core i5, 8 GB RAM).

## Decision

Each service owns its data with its own schema and database user. Database infrastructure is shared.

## Alternatives

- Shared tables across services.
- A separate database server per service.

## Consequences

Good:

- Supports independent change on limited hardware.

Bad:

- No cross-service joins or foreign keys.
