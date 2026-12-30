# 005: PostgreSQL as the source of truth

- Status: Accepted
- Date: 2026-12-30

## Context

The ticketing platform needs reliable, transactional records with strong data rules.

## Decision

Use PostgreSQL as the source of truth.

## Alternatives

- ClickHouse for all records (suits analytics, not transactions).

## Consequences

Good:

- Provides transactions and constraints.

Bad:

- Hot rows need care.
