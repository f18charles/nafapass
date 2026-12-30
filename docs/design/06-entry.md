[Overview](./00-overview.md)

# Entry

Admits each ticket once.

```mermaid
flowchart TD
R["Entry"]
R --> N0["Validation"]
R --> N1["Gate dashboard"]
click N0 href "#validation" "Open"
click N1 href "#gate-dashboard" "Open"
```

- [Validation](#validation)
- [Gate dashboard](#gate-dashboard)

## Validation

```mermaid
flowchart TD
A([Scan or type code]) --> B{Staff assigned to event?}
B -- no --> C[Refuse]
B -- yes --> D{Valid ticket marked used in one update?}
D -- yes --> E([Admitted])
D -- no --> F{Already used?}
F -- yes --> G([Show time used])
F -- no --> H([Not valid])
E & G & H --> I[Log check-in]
```

[Back to Entry](#entry) | [Overview](./00-overview.md)

## Gate dashboard

```mermaid
flowchart TD
A([Open dashboard]) --> B[Count admitted and remaining] --> C[List rejected attempts] --> D([Refresh])
```

[Back to Entry](#entry) | [Overview](./00-overview.md)
