# 010: Organiser deposit for paid events

- Status: Accepted
- Date: 2026-12-30

## Context

When a paid event is cancelled, buyers receive full refunds, leaving transaction costs behind. The platform should not absorb cancellation costs.

## Decision

Paid events require a refundable organiser deposit. It is returned after a successful event. On cancellation, it covers transaction costs and a stated fee, and the rest is returned. Any shortfall is owed by the organiser. The rate, minimum, and fee are fixed in ADR 015: 5% cost rate, KES 2,000 minimum deposit, flat KES 5,000 cancellation fee, and KES 100 minimum paid ticket price.

## Alternatives

- Platform absorbs cancellation costs.
- Keep the whole deposit on cancellation.

## Consequences

Good:

- The platform does not absorb cancellation costs.

Bad:

- Creates a barrier for small organisers.
