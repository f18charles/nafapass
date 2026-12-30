# 002: Monorepo with shared contracts

- Status: Accepted
- Date: 2026-12-30

## Context

The platform consists of multiple services that need to change and be tested together.

## Decision

Keep the project in one monorepo with shared, language-neutral contracts. The contract format is not yet decided.

## Alternatives

- A separate repository per service.

## Consequences

Good:

- Services and contracts can be changed and tested together.

Bad:

- CI must build only what changed.
