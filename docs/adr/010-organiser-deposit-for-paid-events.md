# 010: Organiser deposit for paid events

- Status: Proposed
- Date: 2026-12-30

## Context

When a paid event is cancelled, buyers receive full refunds, leaving transaction costs behind. The platform should not absorb cancellation costs.

## Decision

Paid events require a refundable organiser deposit. It is returned after a successful event. On cancellation, it covers transaction costs and a stated fee, and the rest is returned. Any shortfall is owed by the organiser. Rate, minimum, and fee are not yet decided.

## Alternatives

- Platform absorbs cancellation costs.
- Keep the whole deposit on cancellation.

## Consequences

Good:

- The platform does not absorb cancellation costs.

Bad:

- Creates a barrier for small organisers.
- Rate, minimum, and fee are not yet decided.
