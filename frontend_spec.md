# NafaPass frontend specification

Draft, 1 January 2027

## Scope

One React and TypeScript app in `web/`, styled with Tailwind CSS, serving buyers, organisers, gate staff and platform admins. The current buyer prototype sets the flow. This document changes its look and adds everything else needed.

## Design rules

- Soko Royal theme: warm linen background, royal purple lead, warm orange and deep green accents. The energy comes from large type and solid lead blocks.
- Flat, solid colours only. No gradients, glows or shadows used as decoration.
- Kitenge wax-print patterns (AnkaraBand and AnkaraFrame) frame headers and cards. Forms, tables, prices and QR codes stay on plain white surfaces.
- No glowing or decorative pills. A label appears only when it carries information, such as *Sold out*.
- No filler subtitles or slogans. Every line helps someone decide or act.
- One main button per screen, full width on phones.
- Status always uses words and an icon as well as colour.
- Phone first.

## Colours

| Token | Hex | Use | Text on it |
| --- | --- | --- | --- |
| `ink` | `#261830` | Text, headers, ticket stub top | White |
| `lead` | `#5A228B` | Buttons, links, hero blocks, focus ring | White |
| `lead-hover` | `#45186C` | Lead hover state | White |
| `accent` | `#B94A11` | Highlights, warnings | White |
| `accent-alt` | `#14633E` | Success, *Admitted*, payment confirmed | White |
| `danger` | `#B3261E` | *Not valid*, errors, destructive actions | White |
| `marigold` | `#F2A900` | Hold timer, *Already used*, warnings | Ink only |
| `canvas` | `#FBF6EF` | Page background | Ink |
| `surface` | `#FFFFFF` | Cards, inputs, QR area | Ink |
| `surface-alt` | `#EFE3D5` | Alternate surface | Ink |
| `ink-muted` | `#5A4A63` | Secondary text |  |
| `line` | `#D6C3B3` | Dividers |  |
| `line-strong` | `#6F5B69` | Input borders |  |

Never use marigold as text on a light background. Green and red are never decoration.

## Tailwind setup

Using Tailwind CSS v4, define the tokens once:

```css
@import "tailwindcss";

@theme {
  --color-canvas: #FBF6EF;
  --color-surface: #FFFFFF;
  --color-surface-alt: #EFE3D5;
  --color-line: #D6C3B3;
  --color-line-strong: #6F5B69;
  --color-ink: #261830;
  --color-ink-muted: #5A4A63;
  --color-lead: #5A228B;
  --color-on-lead: #FFFFFF;
  --color-lead-hover: #45186C;
  --color-accent: #B94A11;
  --color-on-accent: #FFFFFF;
  --color-accent-alt: #14633E;
  --color-on-accent-alt: #FFFFFF;
  --color-danger: #B3261E;
  --color-on-danger: #FFFFFF;
  --color-marigold: #F2A900;
  --color-success: #0B6E4F;
  --font-display: "Fraunces", Georgia, serif;
  --font-body: "Manrope", system-ui, sans-serif;
  --font-mono: "Space Mono", monospace;
  --radius-card: 18px;
  --radius-btn: 12px;
  --radius-input: 12px;
  --radius-badge: 8px;
}
```

Use white for `surface`. Components use these names, never raw hex.

**Type:** page title `text-3xl font-display font-extrabold`; section title `text-xl font-display font-bold`; body `text-base`; help text `text-sm text-ink-muted`; codes and prices may use `font-mono`.

**Shape and spacing:** 16px page padding, 12px corners on controls, 18px on cards, 8px on badges, controls at least 48px high.

## Components

| Component | Behaviour and states |
| --- | --- |
| `Button` | Primary, secondary, danger; loading state keeps its label clear and blocks double taps |
| `TextField` | Visible label, error beneath, correct keyboard type |
| `EventCard` | Title, date, venue, starting price, *Sold out* or *Cancelled* |
| `QuantityStepper` | Stops at the per-ID limit and remaining stock, and says why |
| `HoldTimer` | Marigold bar with time left from the server’s expiry time |
| `TicketStub` | Lead or ink top, tear line, QR on white, readable code, *1 of 4* |
| `ScanResult` | Full screen: admitted, already used, not valid, or could not check |
| `ConfirmDialog` | Names the action and its effect, used for cancel and refund |
| `DataTable` | Becomes stacked rows on phones |
| `AnkaraBand`, `AnkaraFrame` | Kitenge wax-print header band and card frame |
| `Empty`, `Error`, `Loading` | Say what happened and offer the next step |

## Screens

### Buyer

| Route | Contents | Cases to handle |
| --- | --- | --- |
| `/` | Published events, search | No events, load failure |
| `/events/:id` | Details, ticket types, prices, quantity | Sold out, sales closed, cancelled |
| `/checkout/details` | Name, phone, ID or passport, phone code | Wrong or expired code, ID limit reached |
| `/checkout/pay` | Total, M-Pesa number, card option | Waiting, failed, unknown, hold expired |
| `/tickets/:orderId` | One stub per ticket, print | Still issuing, refunded, void |
| `/sign-in`, `/register`, `/reset` | Optional account | Unverified email, too many attempts |
| `/account/orders` | Past orders and tickets | None yet |

### Organiser

| Route | Contents |
| --- | --- |
| `/organise` | My events with status and next action |
| `/organise/events/new` | Details, ticket types, per-ID limit, review |
| `/organise/events/:id` | Sales, capacity, check-ins, edit, publish, cancel |
| `/organise/events/:id/staff` | Assign and remove gate staff |
| `/organise/events/:id/money` | Deposit, fees, estimated and actual payout |

### Gate staff

| Route | Contents |
| --- | --- |
| `/gate` | Assigned events |
| `/gate/:eventId` | Camera scan, typed code, full-screen result, admitted count |

### Admin

| Route | Contents |
| --- | --- |
| `/admin/organisers` | Approve or reject |
| `/admin/refunds` | Refund status, retry failures |
| `/admin/payouts` | Review and approve |

## Buyer flow rules

1. Verify the phone and ID, then place the hold. The server enforces the per-ID limit across all paid and pending orders.
2. The timer follows the server’s expiry, so refreshing the page does not reset it.
3. Each payment request carries an idempotency key. Poll the order until it settles.
4. If the result is unknown, say so and keep checking. Do not offer a second charge until the first is resolved.
5. Only the server issues ticket codes. The prototype’s browser-generated codes must be removed.
6. Free orders skip payment.

## Data and security

- All requests go through the gateway under `/api/v1/{service}/`.
- Generate TypeScript types from `contracts/http/`.
- Keep ID numbers and access tokens out of URLs, logs and `localStorage`.
- Hiding a screen is not protection. Services check every permission.
- Guest ticket links must be signed and expire.

## API work needed

These were missing from the contracts in the reviewed snapshot:

- Public ticket types, prices and availability
- Organiser’s per-ID limit
- Tickets for an order, and my orders
- Organiser’s events, sales and check-in figures
- Staff member’s assigned events, and staff removal
- Admin list of organisers waiting for approval

## Folder structure

```
web/src/
  app/           router, providers, layouts
  features/
    events/  checkout/  tickets/  auth/
    organise/  gate/  admin/
  components/    shared UI
  api/           generated types, clients, mocks
  lib/           money, dates, validation
  styles.css     Tailwind theme
```

Proposed libraries, to approve before adding: React Router, TanStack Query, React Hook Form, `qrcode.react`, `@zxing/browser` for scanning, Vitest, Testing Library and Playwright.

## Quality bar

- Text contrast meets WCAG AA; everything works by keyboard.
- Prices show as `KES 1,000`; times show in Africa/Nairobi.
- Usable on a 360px screen and a slow connection. Load organiser, gate and admin code separately.
- The camera needs HTTPS (or localhost), so plan for this when testing on a phone.
- Version one scanning needs a connection. A failed request shows *Could not check*, never *Admitted*.

## Tests

- Quantity stops at the limit.
- Double tapping pay sends one request.
- An expired hold returns the buyer to ticket choice, but a pending payment does not.
- Each scan result shows the right words and icon.
- One end-to-end run: free booking to gate admission.

## Build order

1. Tailwind theme and shared components
2. Buyer flow on mock data
3. Missing endpoints, then real data
4. Gate scanning
5. Organiser screens
6. Admin screens
7. Ankara pattern frames and bands
