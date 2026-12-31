-- Identity service schema (owned by identity_user).
SET search_path TO identity;

CREATE TABLE users (
    id                UUID PRIMARY KEY,
    email             TEXT        NOT NULL,
    email_normalized  TEXT        NOT NULL UNIQUE,
    password_hash     TEXT        NOT NULL,
    email_verified_at TIMESTAMPTZ,
    phone             TEXT,
    phone_verified_at TIMESTAMPTZ,
    is_admin          BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE organisations (
    id             UUID PRIMARY KEY,
    name           TEXT        NOT NULL,
    status         TEXT        NOT NULL CHECK (status IN ('pending', 'approved', 'rejected')),
    created_by     UUID        NOT NULL REFERENCES users(id),
    approved_by    UUID        REFERENCES users(id),
    approved_at    TIMESTAMPTZ,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE organisation_members (
    org_id     UUID        NOT NULL REFERENCES organisations(id) ON DELETE CASCADE,
    user_id    UUID        NOT NULL REFERENCES users(id),
    role       TEXT        NOT NULL CHECK (role IN ('owner', 'organiser', 'staff')),
    active     BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    removed_at TIMESTAMPTZ,
    PRIMARY KEY (org_id, user_id)
);

CREATE INDEX idx_organisation_members_user ON organisation_members (user_id) WHERE active;
CREATE INDEX idx_organisations_status ON organisations (status);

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
