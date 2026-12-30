-- Event ticketing: PostgreSQL schema v2, one schema per service (PostgreSQL 13+)
-- Run once, on an empty database, as a user allowed to create roles.
-- In the monorepo, split each section into that service's migrations/.
--
-- RELATIONSHIPS INSIDE A SERVICE (enforced by foreign keys)
--   identity : organisations N--N users (organisation_members)
--   events   : events 1--N ticket_types; events 1--N event_staff
--   booking  : orders 1--N order_items N--1 inventory
--   billing  : invoices 1--N payments; deposits 1--N payments; payments 1--N refunds
--   ticketing: events 1--N order_lines 1--N tickets 1--N check_ins
--
-- REFERENCES ACROSS SERVICES (plain IDs, no foreign keys; kept in step by messages)
--   identity.users.id          -> orders.buyer_id, event_staff.user_id, check_ins.staff_id
--   identity.organisations.id  -> events.organisation_id, payouts, deposits
--   events.events.id           -> booking, billing, ticketing event_id
--   events.ticket_types.id     -> booking.inventory, ticketing.order_lines
--   booking.orders.id          -> billing.invoices.order_id, ticketing.order_lines
-- Seat holds are in Redis. HTML templates are files.

BEGIN;
CREATE SCHEMA identity;  CREATE SCHEMA events;    CREATE SCHEMA booking;
CREATE SCHEMA billing;   CREATE SCHEMA ticketing; CREATE SCHEMA notifications;

-- ================= identity =================
CREATE TABLE identity.users (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  email text NOT NULL, full_name text NOT NULL, phone text,
  password_hash text NOT NULL, email_verified_at timestamptz,
  is_admin boolean NOT NULL DEFAULT false,
  created_at timestamptz NOT NULL DEFAULT now());

CREATE UNIQUE INDEX ON identity.users (lower(email));

CREATE TABLE identity.organisations (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name text NOT NULL, approved_at timestamptz);

CREATE TABLE identity.organisation_members (
  organisation_id uuid NOT NULL REFERENCES identity.organisations,
  user_id uuid NOT NULL REFERENCES identity.users,
  PRIMARY KEY (organisation_id, user_id));

CREATE INDEX ON identity.organisation_members (user_id);

-- ================= events =================
CREATE TABLE events.events (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  organisation_id uuid NOT NULL,
  title text NOT NULL, description text, venue text NOT NULL,
  starts_at timestamptz NOT NULL,
  ends_at timestamptz NOT NULL CHECK (ends_at > starts_at),
  status text NOT NULL DEFAULT 'draft'
    CHECK (status IN ('draft','published','cancelled','completed')),
  version int NOT NULL DEFAULT 1);

CREATE INDEX ON events.events (organisation_id);

CREATE TABLE events.ticket_types (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  event_id uuid NOT NULL REFERENCES events.events,
  name text NOT NULL,
  price bigint NOT NULL CHECK (price >= 0),
  currency char(3) NOT NULL DEFAULT 'KES',
  capacity int NOT NULL CHECK (capacity >= 0),
  sales_start timestamptz, sales_end timestamptz,
  UNIQUE (event_id, name));

CREATE TABLE events.event_staff (
  event_id uuid NOT NULL REFERENCES events.events,
  user_id uuid NOT NULL,
  PRIMARY KEY (event_id, user_id));

-- ================= booking =================
CREATE TABLE booking.inventory (
  ticket_type_id uuid PRIMARY KEY, event_id uuid NOT NULL,
  name text NOT NULL,
  price bigint NOT NULL CHECK (price >= 0), currency char(3) NOT NULL,
  capacity int NOT NULL CHECK (capacity >= 0),
  sold int NOT NULL DEFAULT 0 CHECK (sold >= 0),
  on_sale boolean NOT NULL DEFAULT true, version int NOT NULL,
  CHECK (sold <= capacity), UNIQUE (ticket_type_id, event_id));

CREATE INDEX ON booking.inventory (event_id);

CREATE TABLE booking.orders (
  id uuid PRIMARY KEY,                      -- same as the Redis hold ID
  event_id uuid NOT NULL, buyer_id uuid,    -- empty for guests
  buyer_name text NOT NULL, buyer_phone text NOT NULL, buyer_email text,
  id_document_type text NOT NULL CHECK (id_document_type IN ('national_id','passport')),
  id_document_enc bytea NOT NULL, id_document_hash text NOT NULL,
  status text NOT NULL CHECK (status IN
    ('awaiting_payment','paid','issued','expired','rejected','refunded')),
  payment_expires_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (id, event_id));

CREATE INDEX ON booking.orders (event_id, buyer_phone);
CREATE INDEX ON booking.orders (event_id, id_document_hash);
CREATE INDEX ON booking.orders (buyer_id) WHERE buyer_id IS NOT NULL;
CREATE INDEX ON booking.orders (payment_expires_at) WHERE status = 'awaiting_payment';

CREATE TABLE booking.order_items (
  order_id uuid NOT NULL, event_id uuid NOT NULL, ticket_type_id uuid NOT NULL,
  quantity int NOT NULL CHECK (quantity > 0),
  unit_price bigint NOT NULL CHECK (unit_price >= 0),
  PRIMARY KEY (order_id, ticket_type_id),
  FOREIGN KEY (order_id, event_id) REFERENCES booking.orders (id, event_id),
  FOREIGN KEY (ticket_type_id, event_id)
    REFERENCES booking.inventory (ticket_type_id, event_id));

CREATE TABLE booking.booking_events (
  id bigserial, hold_id uuid NOT NULL, event_id uuid NOT NULL,
  kind text NOT NULL CHECK (kind IN ('held','payment_started','paid','expired','released')),
  quantity int NOT NULL CHECK (quantity > 0),
  occurred_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (id, occurred_at)) PARTITION BY RANGE (occurred_at);

CREATE TABLE booking.booking_events_2026_12 PARTITION OF booking.booking_events
  FOR VALUES FROM ('2026-12-01 00:00+00') TO ('2027-01-01 00:00+00');

CREATE TABLE booking.booking_events_2027_01 PARTITION OF booking.booking_events
  FOR VALUES FROM ('2027-01-01 00:00+00') TO ('2027-02-01 00:00+00');

-- ================= billing =================
CREATE TABLE billing.invoices (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  number bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
  order_id uuid NOT NULL UNIQUE, event_id uuid NOT NULL,
  template_version int NOT NULL, snapshot jsonb NOT NULL,
  total bigint NOT NULL CHECK (total >= 0), currency char(3) NOT NULL,
  issued_at timestamptz NOT NULL DEFAULT now());

CREATE INDEX ON billing.invoices (event_id);

CREATE TABLE billing.deposits (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),    -- proposed rule, ADR 010
  event_id uuid NOT NULL UNIQUE, organisation_id uuid NOT NULL,
  amount bigint NOT NULL CHECK (amount > 0),
  cancellation_fee bigint NOT NULL CHECK (cancellation_fee >= 0),
  applied bigint NOT NULL DEFAULT 0 CHECK (applied >= 0),
  returned bigint NOT NULL DEFAULT 0 CHECK (returned >= 0),
  shortfall bigint NOT NULL DEFAULT 0 CHECK (shortfall >= 0),
  status text NOT NULL CHECK (status IN ('due','held','settled','owing')),
  CHECK (applied + returned <= amount));

CREATE TABLE billing.payments (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  invoice_id uuid REFERENCES billing.invoices,
  deposit_id uuid REFERENCES billing.deposits,
  provider text NOT NULL, provider_ref text,
  amount bigint NOT NULL CHECK (amount > 0),
  status text NOT NULL CHECK (status IN ('pending','succeeded','failed')),
  created_at timestamptz NOT NULL DEFAULT now(),
  CHECK (num_nonnulls(invoice_id, deposit_id) = 1),
  UNIQUE (provider, provider_ref));

CREATE INDEX ON billing.payments (invoice_id);
CREATE INDEX ON billing.payments (deposit_id);
CREATE INDEX ON billing.payments (created_at) WHERE status = 'pending';

CREATE TABLE billing.provider_callbacks (           -- may arrive before the payment
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  provider text NOT NULL, provider_ref text NOT NULL, body jsonb NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(), processed_at timestamptz);

CREATE INDEX ON billing.provider_callbacks (provider, provider_ref);

CREATE TABLE billing.refunds (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  payment_id uuid NOT NULL REFERENCES billing.payments,
  amount bigint NOT NULL CHECK (amount > 0), reason text NOT NULL,
  status text NOT NULL CHECK (status IN ('pending','succeeded','failed')),
  created_at timestamptz NOT NULL DEFAULT now());

CREATE INDEX ON billing.refunds (payment_id);

CREATE TABLE billing.payouts (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  event_id uuid NOT NULL UNIQUE, organisation_id uuid NOT NULL,
  gross bigint NOT NULL CHECK (gross >= 0),
  refunded bigint NOT NULL CHECK (refunded >= 0),
  fee bigint NOT NULL CHECK (fee >= 0),
  net bigint NOT NULL CHECK (net = gross - refunded - fee),
  status text NOT NULL CHECK (status IN ('pending','paid','cancelled')),
  paid_at timestamptz);

-- ================= ticketing =================
CREATE TABLE ticketing.events (                     -- local copy
  id uuid PRIMARY KEY, title text NOT NULL, venue text NOT NULL,
  starts_at timestamptz NOT NULL, status text NOT NULL, version int NOT NULL);

CREATE TABLE ticketing.event_staff (
  event_id uuid NOT NULL REFERENCES ticketing.events, user_id uuid NOT NULL,
  PRIMARY KEY (event_id, user_id));

CREATE TABLE ticketing.order_lines (
  order_id uuid NOT NULL, ticket_type_id uuid NOT NULL,
  event_id uuid NOT NULL REFERENCES ticketing.events,
  buyer_name text NOT NULL, type_name text NOT NULL,
  quantity int NOT NULL CHECK (quantity > 0),
  PRIMARY KEY (order_id, ticket_type_id),
  UNIQUE (order_id, ticket_type_id, event_id));

CREATE TABLE ticketing.tickets (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  order_id uuid NOT NULL, ticket_type_id uuid NOT NULL, event_id uuid NOT NULL,
  seat_no int NOT NULL CHECK (seat_no > 0), code text NOT NULL UNIQUE,
  status text NOT NULL DEFAULT 'valid' CHECK (status IN ('valid','used','void')),
  used_at timestamptz,
  UNIQUE (order_id, ticket_type_id, seat_no),
  FOREIGN KEY (order_id, ticket_type_id, event_id)
    REFERENCES ticketing.order_lines (order_id, ticket_type_id, event_id));

CREATE INDEX ON ticketing.tickets (event_id, status);

CREATE TABLE ticketing.check_ins (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  request_id uuid NOT NULL UNIQUE,                  -- makes scan retries safe
  event_id uuid NOT NULL REFERENCES ticketing.events,
  ticket_id uuid REFERENCES ticketing.tickets,
  staff_id uuid NOT NULL, entered_code text NOT NULL,
  result text NOT NULL CHECK (result IN ('admitted','already_used','invalid')),
  created_at timestamptz NOT NULL DEFAULT now());

CREATE INDEX ON ticketing.check_ins (event_id, created_at);
CREATE INDEX ON ticketing.check_ins (ticket_id);

-- ================= notifications =================
CREATE TABLE notifications.deliveries (
  message_id uuid NOT NULL,
  channel text NOT NULL CHECK (channel IN ('email','sms')),
  status text NOT NULL CHECK (status IN ('pending','sent','failed','dead')),
  attempts int NOT NULL DEFAULT 0,
  next_attempt_at timestamptz, expires_at timestamptz, sent_at timestamptz,
  PRIMARY KEY (message_id, channel));

CREATE INDEX ON notifications.deliveries (next_attempt_at)
  WHERE status IN ('pending','failed');

-- ========== outbox, inbox, idempotency keys ==========
DO $$
DECLARE s text;
BEGIN
  FOREACH s IN ARRAY ARRAY['identity','events','booking','billing','ticketing'] LOOP
    EXECUTE format('CREATE TABLE %I.outbox (id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
      topic text NOT NULL, payload jsonb NOT NULL,
      created_at timestamptz NOT NULL DEFAULT now(), sent_at timestamptz)', s);
    EXECUTE format('CREATE INDEX ON %I.outbox (created_at) WHERE sent_at IS NULL', s);
    EXECUTE format('CREATE TABLE %I.inbox (message_id uuid PRIMARY KEY,
      processed_at timestamptz NOT NULL DEFAULT now())', s);
  END LOOP;
  FOREACH s IN ARRAY ARRAY['booking','billing'] LOOP
    EXECUTE format('CREATE TABLE %I.idempotency_keys (key text PRIMARY KEY,
      request_hash text NOT NULL, response jsonb,
      created_at timestamptz NOT NULL DEFAULT now())', s);
  END LOOP;
  -- one role per service, limited to its own schema (set LOGIN and passwords per environment)
  FOREACH s IN ARRAY ARRAY['identity','events','booking','billing','ticketing','notifications'] LOOP
    EXECUTE format('CREATE ROLE %I NOLOGIN', s || '_svc');
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', s, s || '_svc');
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA %I TO %I', s, s || '_svc');
    EXECUTE format('GRANT USAGE ON ALL SEQUENCES IN SCHEMA %I TO %I', s, s || '_svc');
  END LOOP;
END $$;

COMMIT;
