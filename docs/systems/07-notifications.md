[Overview](./00-overview.md)

# Notifications

Sends queued email and SMS. One-time codes use the same sender.

```mermaid
flowchart TD
R["Notifications"]
R --> N0["Outbox dispatch"]
click N0 href "#outbox-dispatch" "Open"
```

- [Outbox dispatch](#outbox-dispatch)

## Outbox dispatch

```mermaid
flowchart TD
A([Unsent message]) --> B[Send] --> C{Accepted?}
C -- yes --> D([Set sent_at])
C -- no --> E[Wait longer each time] --> B
```

[Back to Notifications](#notifications) | [Overview](./00-overview.md)
