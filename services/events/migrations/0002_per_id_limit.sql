-- Per-identity ticket limit for an event, across paid and pending orders.
ALTER TABLE events ADD COLUMN per_id_limit INT NOT NULL DEFAULT 4 CHECK (per_id_limit >= 1);
