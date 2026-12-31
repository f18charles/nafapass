-- Events service schema (owned by events_user, search_path=events).

CREATE TABLE events (
    id          UUID PRIMARY KEY,
    org_id      UUID        NOT NULL,
    name        TEXT        NOT NULL,
    description TEXT        NOT NULL DEFAULT '',
    venue_name  TEXT        NOT NULL DEFAULT '',
    timezone    TEXT        NOT NULL DEFAULT 'UTC',
    starts_at   TIMESTAMPTZ NOT NULL,
    ends_at     TIMESTAMPTZ NOT NULL,
    status      TEXT        NOT NULL CHECK (status IN ('draft', 'published', 'cancelled', 'completed')),
    version     BIGINT      NOT NULL DEFAULT 1,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (ends_at > starts_at)
);

CREATE INDEX idx_events_status_ends ON events (status, ends_at);
CREATE INDEX idx_events_org ON events (org_id);

CREATE TABLE ticket_types (
    id            UUID PRIMARY KEY,
    event_id      UUID        NOT NULL REFERENCES events(id) ON DELETE CASCADE,
    name          TEXT        NOT NULL,
    price_cents   BIGINT      NOT NULL CHECK (price_cents >= 0),
    currency_code TEXT        NOT NULL,
    capacity      INT         NOT NULL CHECK (capacity >= 0),
    on_sale_from  TIMESTAMPTZ NOT NULL,
    on_sale_to    TIMESTAMPTZ NOT NULL,
    on_sale       BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (on_sale_to > on_sale_from)
);

CREATE INDEX idx_ticket_types_event ON ticket_types (event_id);

CREATE TABLE event_staff (
    event_id    UUID        NOT NULL REFERENCES events(id) ON DELETE CASCADE,
    user_id     UUID        NOT NULL,
    assigned_by UUID        NOT NULL,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (event_id, user_id)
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
