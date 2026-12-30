# 013: Online-only check-in for version one

- Status: Accepted
- Date: 2026-12-30

## Context

Gate staff need to admit each ticket only once.

## Decision

Version one check-in is online only. A ticket is marked used in one atomic update. Fallback behaviour during a network outage is not yet decided.

## Alternatives

- Offline scanning.

## Consequences

Good:

- Simplest way to guarantee single entry.

Bad:

- Gates depend on the network.
- Fallback is not yet decided.
