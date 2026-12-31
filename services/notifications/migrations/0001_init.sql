-- Notifications service schema (owned by notifications_user, search_path=notifications).

CREATE TABLE deliveries (
    id              UUID PRIMARY KEY,
    message_id      UUID        NOT NULL,
    channel         TEXT        NOT NULL CHECK (channel IN ('email', 'sms')),
    template        TEXT        NOT NULL,
    recipient       TEXT        NOT NULL,
    payload         JSONB       NOT NULL DEFAULT '{}',
    status          TEXT        NOT NULL CHECK (status IN ('pending', 'sent', 'failed', 'dlq', 'bounced', 'expired')),
    priority        BOOLEAN     NOT NULL DEFAULT FALSE,
    attempts        INT         NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    bounce_reason   TEXT,
    bounce_at       TIMESTAMPTZ,
    expires_at      TIMESTAMPTZ,
    next_attempt_at TIMESTAMPTZ,
    sent_at         TIMESTAMPTZ,
    last_error      TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_deliveries_due ON deliveries (priority DESC, next_attempt_at, created_at)
    WHERE status IN ('pending', 'failed');
CREATE INDEX idx_deliveries_message_id ON deliveries (message_id);

CREATE TABLE recipient_links (
    order_id   UUID PRIMARY KEY,
    event_id   UUID,
    email      TEXT        NOT NULL DEFAULT '',
    phone      TEXT        NOT NULL DEFAULT '',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_recipient_links_event ON recipient_links (event_id);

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
