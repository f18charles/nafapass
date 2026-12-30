# 006: Redis seat holds and conditional final sale

- Status: Accepted
- Date: 2026-12-30

## Context

The platform must keep unpaid seat holds out of orders and never oversell tickets.

## Decision

Store seat holds in Redis with expiry. Only checkouts become orders. Complete the final sale with a conditional database update. The hold expiry length is not yet decided.

## Alternatives

- Store held orders in PostgreSQL.

## Consequences

Good:

- Keeps unpaid holds out of orders.
- Ensures tickets are never oversold.

Bad:

- A Redis outage stops new seat holds.
