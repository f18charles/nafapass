# ADR 018: Manual gate fallback during network outages

- Status: Accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

ADR 013 makes version one check-in strictly online-only: a ticket is admitted by one atomic database update, which is what guarantees a ticket admits only once. When a venue's network fails, gates cannot validate codes, and offline scanning was rejected as unsafe. A manual fallback is needed that does not break the single-entry guarantee.

## Decision

We will use a **single designated manual gate with a name-only roster**, kept outside the check-in system, with same-day reconciliation:

1. **Preparation.** Before doors open, staff print one read-only roster for the event: attendee name, ticket tier, and a masked ticket code. No full codes, no national ID or contact details. One copy per gate.
2. **During an outage.** Online gates keep scanning; they are unaffected if their own link is up. At gates that lose connectivity, admission pauses and staff funnel all manual admissions through one designated gate per event. There, staff verify the buyer's government ID (national ID or passport) against the roster name and tier, mark the roster line (time, staff initials), and admit. No codes are validated or stored offline.
3. **Escalation.** The gate lead informs the organiser and platform support immediately when connectivity drops and when it returns, records the outage window in the roster log, and posts a standard notice at the gates. No buyer is turned away while the manual gate is operating.
4. **Reconciliation.** As soon as any internet connection is available (returning network or a phone hotspot), staff enter every manually admitted attendee through the normal check-in endpoint, marking each ticket used in the same atomic update. This must be completed within 24 hours of the outage ending. Roster lines that do not cleanly match one unused ticket are flagged for admin review instead of being admitted.
5. **Roster security.** Rosters are generated only for assigned staff of that event, stay with the gate lead, are reconciled against the system record, and are destroyed after reconciliation. Nothing from the roster can be replayed as a ticket: the code on it is masked.

A residual window remains in which a manually admitted buyer could try another gate before reconciliation; the designated-gate rule and same-day reconciliation exist to keep this rare and detectable, and any attempt is visible in the check-in log.

## Alternatives considered

- Export full ticket codes for offline scanning during outages — rejected: a lost list or device defeats single-entry and leaks credentials.
- Pause all admission until the network returns — rejected: strands paying buyers with no service.
- Full offline mode with local sync — rejected: contradicts ADR 013 and reintroduces the double-admission problem version one avoids.

## Consequences

- Positive: buyers are not stranded by an outage; the atomic mark-used update stays the only source of truth; rosters leak nothing usable.
- Negative: manual admission is slower and relies on staff discipline; reconciliation is manual work; a short residual double-entry window exists by design.
- Follow-up: Ticketing roster export and admin flag handling (issue #19); check-in audit log for reconciliation entries (issue #20).
