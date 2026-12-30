# System overview

```mermaid
flowchart TD
S01["Identity and access"]
S02["Event management"]
S03["Booking"]
S04["Billing"]
S05["Ticketing"]
S06["Entry"]
S07["Notifications"]
S08["Analytics"]
S01 --> S02
S01 --> S03
S02 --> S03
S03 --> S04
S04 --> S05
S05 --> S06
S03 --> S07
S04 --> S07
S03 --> S08
S04 --> S08
click S01 href "./01-identity-access.md" "Open"
click S02 href "./02-event-management.md" "Open"
click S03 href "./03-booking.md" "Open"
click S04 href "./04-billing.md" "Open"
click S05 href "./05-ticketing.md" "Open"
click S06 href "./06-entry.md" "Open"
click S07 href "./07-notifications.md" "Open"
click S08 href "./08-analytics.md" "Open"
```

- [Identity and access](./01-identity-access.md): Who someone is and what they may do.
- [Event management](./02-event-management.md): Organisers set up what is on sale.
- [Booking](./03-booking.md): Holds seats and creates orders.
- [Billing](./04-billing.md): Charges, refunds and organiser payouts.
- [Ticketing](./05-ticketing.md): Issues tickets and renders documents.
- [Entry](./06-entry.md): Admits each ticket once.
- [Notifications](./07-notifications.md): Sends queued email and SMS. One-time codes use the same sender.
- [Analytics](./08-analytics.md): Records behaviour and reports on it.

Scheduled jobs run order expiry, payment status checks, outbox dispatch, partition creation and the monthly export.
