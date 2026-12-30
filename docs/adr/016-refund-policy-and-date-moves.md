# ADR 016: Refund policy for buyer cancellations, date moves, and post-entry requests

- Status: Accepted
- Date: 2026-12-30
- Decision owners: Favor Charles Owuor (f18charles)

## Context

ADR 009 established full refunds on event cancellation, but left buyer-initiated refunds (change of mind), organiser event date changes, and refund requests after ticket check-in undecided. Clear policies are required for Billing, Events, and Ticketing services.

## Decision

We will establish the following refund and date-move policies:

1. **Buyer-initiated cancellations (change of mind)**:
   - Allowed up to **48 hours** before the event start time (organisers may configure between 24 hours and 7 days, defaulting to 48 hours).
   - Non-refundable payment gateway transaction fees are deducted from the refund amount (or absorbed by the organiser if configured).
   - Returned tickets are automatically placed back into active inventory for resale.

2. **Organiser event date moves**:
   - When an organiser reschedules an event date/time after sales have started, buyers are notified immediately.
   - Buyers have **7 days** from notification (or up to 24 hours before the new start time, whichever is earlier) to request a **100% full refund** (transaction costs covered by the organiser's deposit/payout balance).
   - Tickets that are not refunded remain valid for the new date/time.

3. **Refund requests after entry (checked-in tickets)**:
   - Tickets that have already been marked as `used` (checked in) cannot be refunded automatically.
   - Any refund request on a checked-in ticket must be **flagged for manual admin review** (requiring verification with gate staff and organiser regarding dispute, mistaken scan, or duplicate entry).

## Alternatives considered

- No buyer-initiated refunds (final sale only) — rejected: damages buyer trust and leads to chargebacks.
- Full refunds without deducting transaction fees on buyer change of mind — rejected: forces platforms or organisers to absorb payment gateway costs for voluntary cancellations.
- Automatic refunds on date move without time limit — rejected: creates operational instability close to event execution.

## Consequences

- Positive: Clear rules for buyers and organisers; protects buyers during schedule changes; safeguards platforms from absorbing voluntary cancellation gateway fees; handles edge cases securely.
- Negative: Adds refund workflow complexity to Billing and Ticketing services.
- Follow-up: Implement refund rules in Billing (issues #31-#32) and Events date-move cancellation/refund handling (issue #22).
