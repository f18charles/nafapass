[Overview](./00-overview.md)

# Billing

Charges, refunds and organiser payouts.

```mermaid
flowchart TD
R["Billing"]
R --> N0["Payments"]
R --> N1["Refunds"]
R --> N2["Payouts"]
click N0 href "#payments" "Open"
click N1 href "#refunds" "Open"
click N2 href "#payouts" "Open"
```

- [Payments](#payments)
- [Refunds](#refunds)
- [Payouts](#payouts)

## Payments

```mermaid
flowchart TD
A([Request payment]) --> B[Save pending payment] --> C[Provider callback or status check] --> D{Genuine and amount matches?}
D -- no --> E[Reject and flag]
D -- yes --> F{Already processed?}
F -- yes --> G([Ignore])
F -- no --> H{Succeeded?}
H -- no --> I([Mark failed, allow retry])
H -- yes --> J{Seats still available?}
J -- no --> K([Refund])
J -- yes --> L([One transaction: paid, add to sold, issue tickets, queue message])
```

[Back to Billing](#billing) | [Overview](./00-overview.md)

## Refunds

```mermaid
flowchart TD
A([Refund needed]) --> B[Save pending refund] --> C[Send to provider] --> D{Succeeded?}
D -- no --> E[Retry or flag for admin]
D -- yes --> F[Void tickets] --> G([Mark order refunded])
```

[Back to Billing](#billing) | [Overview](./00-overview.md)

## Payouts

```mermaid
flowchart TD
A([Event completed]) --> B{Disputes or refunds open?}
B -- yes --> C[Wait]
B -- no --> D[Gross less refunds and 10% fee] --> E[Admin approves] --> F([Pay organiser])
```

The platform takes 10% of gross ticket sales less refunds. The organiser bears the fee, which is deducted from the payout. The buyer pays the listed ticket price (ADR 024).

[Back to Billing](#billing) | [Overview](./00-overview.md)
