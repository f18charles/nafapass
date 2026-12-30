[Overview](./00-overview.md)

# Analytics

Records behaviour and reports on it.

```mermaid
flowchart TD
R["Analytics"]
R --> N0["Event recording"]
R --> N1["Monthly export"]
R --> N2["Reporting"]
click N0 href "#event-recording" "Open"
click N1 href "#monthly-export" "Open"
click N2 href "#reporting" "Open"
```

- [Event recording](#event-recording)
- [Monthly export](#monthly-export)
- [Reporting](#reporting)

## Event recording

```mermaid
flowchart TD
A([Hold, payment, expiry or release]) --> B([Insert into booking_events])
```

[Back to Analytics](#analytics) | [Overview](./00-overview.md)

## Monthly export

```mermaid
flowchart TD
A([Month ends]) --> B[Copy to ClickHouse, safe to rerun] --> C{Counts match?}
C -- no --> B
C -- yes --> D([Drop old partition if not needed])
```

[Back to Analytics](#analytics) | [Overview](./00-overview.md)

## Reporting

```mermaid
flowchart TD
A([Request report]) --> B{Live figures?}
B -- yes --> C[Query PostgreSQL]
B -- no --> D[Query ClickHouse]
C & D --> E([Show report])
```

[Back to Analytics](#analytics) | [Overview](./00-overview.md)
