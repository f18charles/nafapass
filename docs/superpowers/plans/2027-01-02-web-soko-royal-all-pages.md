# Web Soko Royal theme and all-pages plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Finish the Soko Royal theme on `web/`, then build the missing NafaPass pages and role access with mock data where no API exists.

**Architecture:** React + TypeScript app in `web/`. Tailwind CSS v4 tokens carry the Soko Royal theme. Mock server in `web/src/api/mocks.ts` mirrors identity roles from the identity schema. Role guards and role-aware header live in `web/src/app/`.

**Tech Stack:** React, TypeScript, Vite, Tailwind CSS v4, React Router, TanStack Query, Vitest, Testing Library, Playwright.

**Spec:** GitHub issues #116 (Soko Royal theme) and #115 (all pages).

## Global Constraints

- Keep routing, API code, logic, tests and `qrcode.react`.
- Do not copy sample data, theme switcher, fake QR code or unused dependencies from `f18charles/nafapass-web`.
- Forms, tables, prices and QR codes stay on plain surfaces.
- Flat fills only; no gradients.
- No new npm dependencies.
- Do not push without permission.
- List every mock when work finishes.
- Build order: customer, gate, organiser, admin.

## Role model from identity service

- Session JWT claims: `sub`, `kind`, `sid`, optional `org_id`, optional `phone`, optional `admin`.
- `organisation_members.role` values: `owner`, `organiser`, `staff`.
- `users.is_admin` becomes the `admin` claim.
- Mock mapping: `owner` -> organiser, `organiser` -> event manager, `staff` -> gate staff, `admin` -> platform admin, no org -> customer.

---

### Task 1: Finish shared Soko Royal theme tokens and components

**Files:**
- Modify: `web/src/styles.css`
- Modify: `web/index.html`
- Create: `web/src/components/AnkaraPatterns.tsx`
- Modify: `web/src/components/Button.tsx`, `QuantityStepper.tsx`, `States.tsx`, `EventCard.tsx`, `TextField.tsx`, `TicketStub.tsx`, `DataTable.tsx`
- Modify: `web/src/features/events/EventPage.tsx`
- Delete: `web/docs/SOKO_ROYAL_THEME_PLAN.md`

- [x] Add Soko Royal colour, font and radius tokens.
- [x] Add Fraunces, Manrope and Space Mono font links.
- [x] Add AnkaraBand and AnkaraFrame with Kitenge pattern.
- [x] Update shared components used by event page.
- [x] Restyle event page.
- [x] Fix all remaining old token classes (`page`, `muted`, `action`, `field`).
- [x] Move raw SVG pattern hex values to CSS custom properties.
- [x] Update `frontend_spec.md` design tokens and rules.
- [x] Delete rogue plan file.
- [x] Run typecheck, lint, tests, build.
- [ ] Show event page to developer before continuing.

### Task 2: Mock identity roles and session helpers

**Files:**
- Modify: `web/src/api/mocks.ts`
- Modify: `web/src/api/auth.ts`
- Modify: `web/src/features/auth/SignInPage.tsx`
- Test: `web/src/api/mocks.test.ts`, `web/src/api/auth.test.ts`

- [x] Add demo mock accounts: buyer, owner, manager, gate, admin.
- [x] Return mock JWT with `role`, `org_id`, `admin` claims on sign-in.
- [x] Add `getSessionRole`, `useSessionRole`, `getRoleHome` helpers.
- [x] Enforce admin role on mock admin routes.
- [x] Route sign-in to role home or return path.
- [x] Add tests for mock role claims and admin guard.
- [x] Run tests and typecheck for role changes.

### Task 3: Shared auth, header and routing

- [ ] Create RequireRole guard: signed-out goes to `/sign-in` with return path; wrong role shows "No access".
- [ ] Make header links depend on signed-in role.
- [ ] Register all missing routes.
- [ ] Add shared "No access" state and "Not found" route.

### Task 4: Customer pages 1-11

- [ ] 1 Events (`/`): add filters, link to 10.
- [ ] 10 Find my ticket (`/find-ticket`): phone verification and mock lookup.
- [ ] 11 Profile (`/account`): profile from mock session.
- [ ] 7 Register: email verification step.
- [ ] 5 Tickets: audit invoice and refund status.
- [ ] Reuse and audit 2, 3, 4, 6, 8, 9.

### Task 5: Gate pages 21-22

- [ ] 21 My events (`/gate`): assigned events.
- [ ] 22 Scanner (`/gate/:eventId`): audit four results and admitted count.

### Task 6: Organiser pages 12-20

- [ ] 12 Apply (`/organise/apply`): form and status.
- [ ] 16 Bookings (`/organise/events/:id/bookings`): search and view.
- [ ] 19 Team (`/organise/team`): event managers and events.
- [ ] 20 Settings (`/organise/settings`): organisation details.
- [ ] Reuse and audit 13, 14, 15, 17, 18.
- [ ] Enforce event manager limits on 14, 18, 19, 20.

### Task 7: Admin pages 23-27

- [ ] 23 Overview (`/admin`): totals and action items.
- [ ] 27 Users and events (`/admin/users`): search and view.
- [ ] Reuse and audit 24, 25, 26; add reject reason and confirm dialogs.

### Task 8: Finish

- [ ] Audit loading, empty and error states plus back links on every page.
- [ ] Audit confirm before cancel, refund and payout.
- [ ] Add tests for new behaviour and failure cases.
- [ ] Run typecheck, lint, tests and build.
- [ ] Update docs and list every mock in the final report.
