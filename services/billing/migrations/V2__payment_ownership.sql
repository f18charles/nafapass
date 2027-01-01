-- Payer ownership for payment status reads.
ALTER TABLE billing.payments ADD COLUMN owner_subject TEXT;
ALTER TABLE billing.payments ADD COLUMN owner_kind TEXT;
