# NafaPass pages, navigation and data flows

## Pages

"Exists" means the route is in `web/src/app/router.tsx`. "Planned" means it is not.

| Group | Page | Route | Status |
|---|---|---|---|
| Customer | Event list | `/` | Exists |
| Customer | Event and ticket picker | `/events/:id` | Exists |
| Customer | Guest details and phone code | `/checkout/details` | Exists |
| Customer | Payment | `/checkout/pay` | Exists |
| Customer | Tickets | `/tickets/:orderId` | Exists |
| Customer | Sign in, register, reset | `/sign-in`, `/register`, `/reset` | Exists |
| Customer | My orders | `/account/orders` | Exists |
| Customer | Recover a guest ticket | `/find-ticket` | Exists |
| Customer | Profile | `/account` | Exists |
| Organiser | Apply and status | `/organise/apply` | Exists |
| Organiser | Events overview | `/organise` | Exists |
| Organiser | Create event | `/organise/events/new` | Exists |
| Organiser | Event dashboard | `/organise/events/:id` | Exists |
| Organiser | Gate staff | `/organise/events/:id/staff` | Exists |
| Organiser | Money | `/organise/events/:id/money` | Exists |
| Organiser | Bookings | `/organise/events/:id/bookings` | Exists |
| Organiser (owner) | Team and managers | `/organise/team` | Exists |
| Organiser (owner) | Settings | `/organise/settings` | Exists |
| Gate staff | My events | `/gate` | Exists |
| Gate staff | Scanner, result, count | `/gate/:eventId` | Exists |
| Admin | Overview | `/admin` | Exists |
| Admin | Organiser approvals | `/admin/organisers` | Exists |
| Admin | Refunds | `/admin/refunds` | Exists |
| Admin | Payouts | `/admin/payouts` | Exists |
| Admin | Users and events | `/admin/users` | Exists |
| All | Not found | `*` | Exists |

Event managers use the organiser event pages for assigned events only, without money, team or settings. That role is a proposal.

## Navigation

### Customer
```mermaid
flowchart TD
  Home["Event list"] --> Event["Event and tickets"] --> Details["Details and phone code"]
  Details --> Free{"Total is zero?"}
  Free -- yes --> Ticket["Tickets"]
  Free -- no --> Pay["Payment"]
  Pay -- paid --> Ticket
  Pay -- failed --> Pay
  Pay -- order expired --> Event
  Home --> Sign["Sign in or register"] --> Orders["My orders"] --> Ticket
  Home --> Find["Find guest ticket"] --> Ticket
```

### Organiser and event manager
```mermaid
flowchart TD
  In["Sign in"] --> Has{"Approved organiser or assigned manager?"}
  Has -- no --> Apply["Apply and wait"]
  Has -- yes --> List["Events overview"]
  List -- owner --> New["Create event"] --> Dash["Event dashboard"]
  List --> Dash
  Dash --> Staff["Gate staff"]
  Dash --> Book["Bookings"]
  Dash -- owner --> Money["Money"]
  List -- owner --> Team["Team"]
  List -- owner --> Set["Settings"]
```

### Gate staff
```mermaid
flowchart TD
  In["Sign in"] --> Mine["My events"] --> Scan["Scanner"] --> Res{"Result"}
  Res --> Ok["Admitted"]
  Res --> Used["Already used"]
  Res --> Bad["Not valid"]
  Res --> Err["Could not check"]
  Ok & Used & Bad --> Scan
  Err -- retry same code --> Scan
```

### Platform admin
```mermaid
flowchart TD
  In["Sign in"] --> Home["Overview"]
  Home --> Org["Organiser approvals"]
  Home --> Ref["Refunds"]
  Home --> Payo["Payouts"]
  Home --> Users["Users and events"]
```

## Data flows

Arrows between services are calls (solid) or messages (dotted).

### Publish an event
```mermaid
flowchart LR
  UI["Web"] --> GW["Gateway"] --> EV["Events"]
  EV --> ID["Identity: approval"]
  EV --> BL["Billing: deposit"]
  EV -.->|"event.published"| BK["Booking"]
  EV -.->|"event.published"| TK["Ticketing"]
```

### Book and pay
```mermaid
flowchart LR
  UI["Web"] -- verify phone --> ID["Identity"]
  UI -- hold and checkout --> BK["Booking"]
  BK --> RD[("Redis holds")]
  BK -.->|"order.created"| BL["Billing"]
  UI -- pay and check status --> BL
  BL <--> PR["Payment provider"]
  BL -.->|"payment.succeeded or invoice.settled"| BK
  BK -.->|"order.paid"| TK["Ticketing"]
  TK -.->|"tickets.issued"| NT["Notifications"]
  UI -- view tickets --> TK
```

### Check in
```mermaid
flowchart LR
  Phone["Gate phone"] -- code and retry key --> TK["Ticketing"]
  TK -- mark used once --> DB[("Ticketing schema")]
  DB --> TK -- result --> Phone
```

### Cancel, refund and payout
```mermaid
flowchart LR
  EV["Events"] -.->|"event.cancelled"| BK["Booking"]
  EV -.->|"event.cancelled"| BL["Billing"]
  EV -.->|"event.cancelled"| TK["Ticketing"]
  EV -.->|"event.cancelled"| NT["Notifications"]
  BL -- refund --> PR["Payment provider"]
  BL -.->|"refund.completed"| TK
  Done["Events: completed"] -.->|"event.completed"| BL
  BL -- admin approves --> Pay["Organiser payout"]
```
