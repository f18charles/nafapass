-- Ticketing service schema (owned by ticketing_user, search_path=ticketing).

CREATE TABLE events (
    event_id    UUID PRIMARY KEY,
    name        TEXT        NOT NULL DEFAULT '',
    venue_name  TEXT        NOT NULL DEFAULT '',
    starts_at   TIMESTAMPTZ,
    ends_at     TIMESTAMPTZ,
    status      TEXT        NOT NULL DEFAULT 'published',
    version     BIGINT      NOT NULL DEFAULT 1,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE event_staff (
    event_id UUID NOT NULL,
    user_id  UUID NOT NULL,
    PRIMARY KEY (event_id, user_id)
);

CREATE TABLE orders (
    order_id   UUID PRIMARY KEY,
    event_id   UUID        NOT NULL,
    status     TEXT        NOT NULL CHECK (status IN ('paid', 'cancelled')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE order_items (
    order_id       UUID NOT NULL REFERENCES orders(order_id) ON DELETE CASCADE,
    ticket_type_id UUID NOT NULL,
    quantity       INT  NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, ticket_type_id)
);

CREATE TABLE cancelled_events (
    event_id     UUID PRIMARY KEY,
    reason       TEXT        NOT NULL DEFAULT '',
    cancelled_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE cancelled_orders (
    order_id     UUID PRIMARY KEY,
    cancelled_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE tickets (
    ticket_id          UUID PRIMARY KEY,
    order_id           UUID        NOT NULL,
    event_id           UUID        NOT NULL,
    ticket_type_id     UUID        NOT NULL,
    seat_no            INT         NOT NULL CHECK (seat_no > 0),
    code               TEXT        NOT NULL UNIQUE,
    status             TEXT        NOT NULL CHECK (status IN ('valid', 'used', 'void')),
    used_at            TIMESTAMPTZ,
    voided_at          TIMESTAMPTZ,
    flagged_for_admin  BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (order_id, ticket_type_id, seat_no)
);

CREATE INDEX idx_tickets_order ON tickets (order_id);
CREATE INDEX idx_tickets_event ON tickets (event_id);

CREATE TABLE check_ins (
    idempotency_key TEXT PRIMARY KEY,
    request_hash    BYTEA       NOT NULL,
    ticket_id       UUID,
    event_id        UUID        NOT NULL,
    code            TEXT        NOT NULL,
    staff_id        UUID        NOT NULL,
    client_ip       TEXT        NOT NULL DEFAULT '',
    result          TEXT        NOT NULL CHECK (result IN ('admitted', 'already_used', 'invalid', 'void')),
    used_at         TIMESTAMPTZ,
    scanned_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_check_ins_event_time ON check_ins (event_id, scanned_at);
CREATE INDEX idx_check_ins_client_ip_time ON check_ins (client_ip, scanned_at);

CREATE TABLE outbox (
    id           BIGSERIAL PRIMARY KEY,
    routing_key  TEXT        NOT NULL,
    payload      JSONB       NOT NULL,
    headers      JSONB       NOT NULL DEFAULT '{}',
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    attempts     INT         NOT NULL DEFAULT 0
);

CREATE INDEX idx_outbox_unpublished ON outbox (created_at) WHERE published_at IS NULL;

CREATE TABLE inbox (
    message_id   UUID        PRIMARY KEY,
    consumer     TEXT        NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
