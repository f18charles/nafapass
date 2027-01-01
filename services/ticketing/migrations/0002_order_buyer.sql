-- Buyer ownership and recipient details for order ticket views.
ALTER TABLE orders ADD COLUMN buyer_user_id UUID;
ALTER TABLE orders ADD COLUMN recipient_phone TEXT NOT NULL DEFAULT '';
ALTER TABLE orders ADD COLUMN recipient_email TEXT NOT NULL DEFAULT '';
CREATE INDEX idx_orders_buyer_user ON orders (buyer_user_id) WHERE buyer_user_id IS NOT NULL;
