-- Tells whether the bank has already posted a payment.
CREATE INDEX account_operations_payment_idx ON payment.account_operations (payment_id) WHERE payment_id IS NOT NULL;
