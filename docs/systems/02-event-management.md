[Overview](./00-overview.md)

# Event management

Organisers set up what is on sale.

```mermaid
flowchart TD
R["Event management"]
R --> N0["Organiser approval"]
R --> N1["Event setup and publishing"]
R --> N2["Staff assignment"]
R --> N3["Event cancellation"]
click N0 href "#organiser-approval" "Open"
click N1 href "#event-setup-and-publishing" "Open"
click N2 href "#staff-assignment" "Open"
click N3 href "#event-cancellation" "Open"
```

- [Organiser approval](#organiser-approval)
- [Event setup and publishing](#event-setup-and-publishing)
- [Staff assignment](#staff-assignment)
- [Event cancellation](#event-cancellation)

## Organiser approval

```mermaid
flowchart TD
A([Apply]) --> B[Admin reviews] --> C{Approved?}
C -- no --> D[Send reason]
C -- yes --> E([Set approved_at])
```

[Back to Event management](#event-management) | [Overview](./00-overview.md)

## Event setup and publishing

```mermaid
flowchart TD
A([Create draft]) --> B[Add venue and dates] --> C[Add ticket types, prices, capacity] --> D{Complete and organisation approved?}
D -- no --> B
D -- yes --> E([Published])
```

[Back to Event management](#event-management) | [Overview](./00-overview.md)

## Staff assignment

```mermaid
flowchart TD
A([Enter staff email]) --> B{Verified account?}
B -- no --> C[Invite to register]
B -- yes --> D([Add to event_staff])
```

[Back to Event management](#event-management) | [Overview](./00-overview.md)

## Event cancellation

```mermaid
flowchart TD
A([Cancel event]) --> B[Stop sales, release holds] --> C[Void tickets] --> D[Queue refunds] --> E[Cancel payout] --> F([Notify buyers])
```

[Back to Event management](#event-management) | [Overview](./00-overview.md)
