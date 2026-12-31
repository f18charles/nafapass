-- Holder ID documents are sensitive (ADR 011): store encrypted value and keyed hash only.
ALTER TABLE orders ADD COLUMN holder_id_encrypted BYTEA;
ALTER TABLE orders ADD COLUMN holder_id_hash BYTEA NOT NULL DEFAULT '\x'::bytea;
ALTER TABLE orders DROP COLUMN holder_id;
