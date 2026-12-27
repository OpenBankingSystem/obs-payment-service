-- Anti-fraud can hold a submitted payment, or decline it before the bank ever sees it.
ALTER TABLE payment.payments DROP CONSTRAINT payments_state_check;
ALTER TABLE payment.payments ADD CONSTRAINT payments_state_check CHECK (state IN
    ('DRAFT','READY','AUTHORIZED','UNDER_REVIEW','QUEUED','SENDING','IN_BANK','EXECUTED','REJECTED','FAILED','CANCELLED'));
DO $$
DECLARE name text;
BEGIN
    FOR name IN SELECT conname FROM pg_constraint WHERE conrelid = 'payment.payments'::regclass AND contype = 'c'
        AND pg_get_constraintdef(oid) LIKE '%IN_BANK%' AND conname <> 'payments_state_check'
    LOOP EXECUTE format('ALTER TABLE payment.payments DROP CONSTRAINT %I', name); END LOOP;
END $$;
ALTER TABLE payment.payments ADD CONSTRAINT payments_authorized_check CHECK
    (state NOT IN ('AUTHORIZED','UNDER_REVIEW','QUEUED','SENDING','IN_BANK','EXECUTED','REJECTED','FAILED') OR authorization_reference IS NOT NULL);
ALTER TABLE payment.payments ADD CONSTRAINT payments_bank_id_check CHECK
    (state NOT IN ('IN_BANK','EXECUTED','REJECTED') OR bank_payment_id IS NOT NULL
     OR (state = 'REJECTED' AND COALESCE(failure_code, '') LIKE 'SECURITY_REVIEW_%'));

-- Kept apart from payments: polling must not change the payment revision the customer works with.
CREATE TABLE payment.risk_reviews (
    payment_id UUID PRIMARY KEY REFERENCES payment.payments (payment_id),
    assessment_id UUID NOT NULL UNIQUE,
    next_check_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    resolved_at TIMESTAMPTZ
);
CREATE INDEX risk_reviews_due_idx ON payment.risk_reviews (next_check_at) WHERE resolved_at IS NULL;
