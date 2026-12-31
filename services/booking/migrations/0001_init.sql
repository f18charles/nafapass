-- Booking service schema (owned by booking_user, search_path=booking).

CREATE TABLE orders (
    id              UUID PRIMARY KEY,
    event_id        UUID        NOT NULL,
    status          TEXT        NOT NULL CHECK (status IN ('pending', 'paid', 'rejected', 'expired', 'refunded')),
    total_cents     BIGINT      NOT NULL CHECK (total_cents >= 0),
    currency_code   TEXT        NOT NULL,
    hold_token      TEXT        NOT NULL UNIQUE,
    holder_phone    TEXT        NOT NULL DEFAULT '',
    holder_id       TEXT        NOT NULL DEFAULT '',
    guest_email     TEXT        NOT NULL DEFAULT '',
    idempotency_key TEXT,
    expires_at      TIMESTAMPTZ NOT NULL,
    version         BIGINT      NOT NULL DEFAULT 1,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_orders_status_expires ON orders (status, expires_at);

CREATE TABLE order_items (
    id               BIGSERIAL PRIMARY KEY,
    order_id         UUID   NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    ticket_type_id   UUID   NOT NULL,
    quantity         INT    NOT NULL CHECK (quantity > 0),
    unit_price_cents BIGINT NOT NULL CHECK (unit_price_cents >= 0),
    UNIQUE (order_id, ticket_type_id)
);

CREATE TABLE inventory (
    ticket_type_id  UUID   PRIMARY KEY,
    event_id        UUID   NOT NULL,
    capacity        INT    NOT NULL CHECK (capacity >= 0),
    sold            INT    NOT NULL DEFAULT 0 CHECK (sold >= 0),
    price_cents     BIGINT NOT NULL CHECK (price_cents >= 0),
    currency_code   TEXT   NOT NULL DEFAULT 'KES',
    on_sale         BOOLEAN NOT NULL DEFAULT TRUE,
    version         BIGINT NOT NULL DEFAULT 1,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (sold <= capacity)
);

CREATE INDEX idx_inventory_event ON inventory (event_id);

CREATE TABLE booking_events (
    event_id        UUID PRIMARY KEY,
    org_id          UUID,
    name            TEXT        NOT NULL DEFAULT '',
    starts_at       TIMESTAMPTZ,
    ends_at         TIMESTAMPTZ,
    is_free         BOOLEAN     NOT NULL DEFAULT FALSE,
    status          TEXT        NOT NULL DEFAULT 'published',
    version         BIGINT      NOT NULL DEFAULT 1,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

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

CREATE TABLE inbox_offsets (
    consumer         TEXT NOT NULL,
    aggregate_id     TEXT NOT NULL,
    last_version     BIGINT NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, aggregate_id)
);

CREATE TABLE idempotency_keys (
    key             TEXT        PRIMARY KEY,
    endpoint        TEXT        NOT NULL,
    request_hash    BYTEA       NOT NULL,
    response_code   INT,
    response_body   JSONB,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_idempotency_expires ON idempotency_keys (expires_at);
