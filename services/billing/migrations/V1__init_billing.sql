-- Billing service schema (owned by billing_user).
SET search_path TO billing;

CREATE SEQUENCE invoice_number_seq START 1;

CREATE TABLE invoices (
    id               UUID        PRIMARY KEY,
    invoice_number   TEXT        NOT NULL UNIQUE,
    order_id         UUID        NOT NULL UNIQUE,
    event_id         UUID        NOT NULL,
    total_cents      BIGINT      NOT NULL CHECK (total_cents >= 0),
    currency_code    TEXT        NOT NULL,
    is_free          BOOLEAN     NOT NULL,
    status           TEXT        NOT NULL CHECK (status IN ('open', 'settled')),
    template_version TEXT        NOT NULL,
    snapshot         JSONB       NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    settled_at       TIMESTAMPTZ
);

CREATE INDEX idx_invoices_event ON invoices (event_id);

CREATE TABLE deposits (
    id                     UUID        PRIMARY KEY,
    event_id               UUID        NOT NULL UNIQUE,
    org_id                 UUID        NOT NULL,
    expected_gross_cents   BIGINT      NOT NULL CHECK (expected_gross_cents >= 0),
    amount_cents           BIGINT      NOT NULL CHECK (amount_cents > 0),
    currency_code          TEXT        NOT NULL,
    state                  TEXT        NOT NULL CHECK (state IN ('due', 'pending', 'held', 'returned', 'applied')),
    actual_costs_cents     BIGINT      NOT NULL DEFAULT 0,
    cancellation_fee_cents BIGINT      NOT NULL DEFAULT 0,
    returned_cents         BIGINT      NOT NULL DEFAULT 0,
    shortfall_cents        BIGINT      NOT NULL DEFAULT 0,
    shortfall_paid_at      TIMESTAMPTZ,
    created_at             TIMESTAMPTZ NOT NULL,
    updated_at             TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_deposits_org_shortfall ON deposits (org_id) WHERE shortfall_cents > 0 AND shortfall_paid_at IS NULL;

CREATE TABLE payments (
    id             UUID        PRIMARY KEY,
    purpose        TEXT        NOT NULL CHECK (purpose IN ('invoice', 'deposit')),
    invoice_id     UUID        REFERENCES invoices(id),
    deposit_id     UUID        REFERENCES deposits(id),
    order_id       UUID,
    provider       TEXT        NOT NULL,
    provider_ref   TEXT        UNIQUE,
    amount_cents   BIGINT      NOT NULL CHECK (amount_cents > 0),
    currency_code  TEXT        NOT NULL,
    phone          TEXT,
    status         TEXT        NOT NULL CHECK (status IN ('pending', 'succeeded', 'failed')),
    created_at     TIMESTAMPTZ NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL,
    succeeded_at   TIMESTAMPTZ,
    CHECK ((purpose = 'invoice' AND invoice_id IS NOT NULL) OR (purpose = 'deposit' AND deposit_id IS NOT NULL))
);

CREATE INDEX idx_payments_invoice ON payments (invoice_id);
CREATE INDEX idx_payments_deposit ON payments (deposit_id);
CREATE INDEX idx_payments_order ON payments (order_id);
CREATE INDEX idx_payments_pending ON payments (created_at) WHERE status = 'pending';

CREATE TABLE refunds (
    id              UUID        PRIMARY KEY,
    payment_id      UUID        NOT NULL REFERENCES payments(id),
    order_id        UUID,
    event_id        UUID        NOT NULL,
    amount_cents    BIGINT      NOT NULL CHECK (amount_cents > 0),
    currency_code   TEXT        NOT NULL,
    reason          TEXT        NOT NULL,
    status          TEXT        NOT NULL CHECK (status IN ('pending', 'completed', 'failed', 'needs_admin')),
    provider_ref    TEXT,
    attempts        INT         NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ,
    last_error_code TEXT,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    completed_at    TIMESTAMPTZ,
    UNIQUE (payment_id, reason)
);

CREATE INDEX idx_refunds_order ON refunds (order_id);
CREATE INDEX idx_refunds_event ON refunds (event_id);
CREATE INDEX idx_refunds_retry ON refunds (next_attempt_at) WHERE status IN ('pending', 'failed');

CREATE TABLE payouts (
    id             UUID        PRIMARY KEY,
    event_id       UUID        NOT NULL UNIQUE,
    org_id         UUID        NOT NULL,
    gross_cents    BIGINT      NOT NULL CHECK (gross_cents >= 0),
    refunds_cents  BIGINT      NOT NULL CHECK (refunds_cents >= 0),
    fee_cents      BIGINT      NOT NULL CHECK (fee_cents >= 0),
    deposit_cents  BIGINT      NOT NULL CHECK (deposit_cents >= 0),
    net_cents      BIGINT      NOT NULL,
    currency_code  TEXT        NOT NULL,
    status         TEXT        NOT NULL CHECK (status IN ('pending_approval', 'approved', 'paid', 'cancelled')),
    created_at     TIMESTAMPTZ NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL,
    approved_at    TIMESTAMPTZ,
    approved_by    UUID
);

CREATE TABLE callbacks (
    id              BIGSERIAL   PRIMARY KEY,
    provider        TEXT        NOT NULL,
    payment_ref     TEXT        NOT NULL,
    result          TEXT        NOT NULL,
    amount_cents    BIGINT      NOT NULL,
    currency_code   TEXT        NOT NULL,
    occurred_at     TIMESTAMPTZ NOT NULL,
    received_at     TIMESTAMPTZ NOT NULL,
    signature_valid BOOLEAN     NOT NULL,
    processed_at    TIMESTAMPTZ,
    outcome         TEXT,
    UNIQUE (provider, payment_ref, result, amount_cents, currency_code, occurred_at)
);

CREATE INDEX idx_callbacks_unprocessed ON callbacks (provider, payment_ref) WHERE processed_at IS NULL;

CREATE TABLE cancelled_events (
    event_id     UUID        PRIMARY KEY,
    reason       TEXT        NOT NULL,
    cancelled_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE outbox (
    id           BIGSERIAL   PRIMARY KEY,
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

CREATE TABLE idempotency_keys (
    key           TEXT        PRIMARY KEY,
    endpoint      TEXT        NOT NULL,
    request_hash  BYTEA       NOT NULL,
    response_code INT,
    response_body JSONB,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at    TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_idempotency_expires ON idempotency_keys (expires_at);
