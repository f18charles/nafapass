# 013: Online-only check-in for version one

- Status: Accepted
- Date: 2026-12-30

## Context

Gate staff need to admit each ticket only once.

## Decision

Version one check-in is online only. A ticket is marked used in one atomic update. If the venue network fails, gates use the manual fallback defined in ADR 018.

## Alternatives

- Offline scanning.

## Consequences

Good:

- Simplest way to guarantee single entry.

Bad:

- Gates depend on the network; outages fall back to the slower manual process in ADR 018.
