[Overview](./00-overview.md)

# Booking

Holds seats and creates orders.

```mermaid
flowchart TD
R["Booking"]
R --> N0["Seat holds"]
R --> N1["Checkout"]
R --> N2["Expiry"]
click N0 href "#seat-holds" "Open"
click N1 href "#checkout" "Open"
click N2 href "#expiry" "Open"
```

- [Seat holds](#seat-holds)
- [Checkout](#checkout)
- [Expiry](#expiry)

## Seat holds

```mermaid
flowchart TD
A([Choose tickets]) --> B{Verified and within limits?}
B -- no --> C[Refuse]
B -- yes --> D{Seats free? Checked and held atomically in Redis}
D -- no --> E[Sold out]
D -- yes --> F([Hold with expiry])
```

[Back to Booking](#booking) | [Overview](./00-overview.md)

## Checkout

```mermaid
flowchart TD
A([Confirm hold]) --> B{Hold still live?}
B -- no --> C[Choose again]
B -- yes --> D[Create order and invoice] --> E{Total is zero?}
E -- yes --> F([Fulfil now])
E -- no --> G([Awaiting payment])
```

[Back to Booking](#booking) | [Overview](./00-overview.md)

## Expiry

```mermaid
flowchart TD
A([Timer ends]) --> B{Order paid?}
B -- yes --> C([Do nothing])
B -- no --> D[Release seats] --> E[Mark any order expired] --> F([Record booking event])
```

[Back to Booking](#booking) | [Overview](./00-overview.md)
