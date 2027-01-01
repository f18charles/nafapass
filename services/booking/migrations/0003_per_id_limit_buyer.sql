-- Per-identity ticket limit and account order ownership.
ALTER TABLE booking_events ADD COLUMN per_id_limit INT NOT NULL DEFAULT 4 CHECK (per_id_limit >= 1);
ALTER TABLE orders ADD COLUMN buyer_user_id UUID;
CREATE INDEX idx_orders_buyer_user ON orders (buyer_user_id) WHERE buyer_user_id IS NOT NULL;
