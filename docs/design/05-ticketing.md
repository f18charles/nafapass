[Overview](./00-overview.md)

# Ticketing

Issues tickets and renders documents.

```mermaid
flowchart TD
R["Ticketing"]
R --> N0["Issuing"]
R --> N1["Document rendering"]
click N0 href "#issuing" "Open"
click N1 href "#document-rendering" "Open"
```

- [Issuing](#issuing)
- [Document rendering](#document-rendering)

## Issuing

```mermaid
flowchart TD
A([Order paid or free]) --> B{Tickets already issued?}
B -- yes --> C([Stop])
B -- no --> D[One random unique code per seat] --> E([Mark order issued])
```

[Back to Ticketing](#ticketing) | [Overview](./00-overview.md)

## Document rendering

```mermaid
flowchart TD
A([Open secure link]) --> B{Allowed?}
B -- no --> C[Refuse]
B -- yes --> D[Load records] --> E[Fill HTML template] --> F[Draw QR from code] --> G([Show or print])
```

[Back to Ticketing](#ticketing) | [Overview](./00-overview.md)
