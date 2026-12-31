-- A payment whose bank answer was lost may have moved money. It is not FAILED: lookups go on until the bank decides.
ALTER TABLE payment.payments DROP CONSTRAINT payments_state_check;
ALTER TABLE payment.payments ADD CONSTRAINT payments_state_check CHECK (state IN
    ('DRAFT','READY','AUTHORIZED','UNDER_REVIEW','QUEUED','SENDING','OUTCOME_UNKNOWN','IN_BANK','EXECUTED','REJECTED','FAILED','CANCELLED'));
ALTER TABLE payment.payments DROP CONSTRAINT payments_authorized_check;
ALTER TABLE payment.payments ADD CONSTRAINT payments_authorized_check CHECK
    (state NOT IN ('AUTHORIZED','UNDER_REVIEW','QUEUED','SENDING','OUTCOME_UNKNOWN','IN_BANK','EXECUTED','REJECTED','FAILED') OR authorization_reference IS NOT NULL);

-- Payments that earlier versions gave up on after they had reached the bank connector.
CREATE TEMPORARY TABLE unresolved ON COMMIT DROP AS
    SELECT p.payment_id FROM payment.payments p JOIN payment.dispatch_outbox d USING (payment_id)
    WHERE p.state = 'FAILED' AND p.failure_code = 'DISPATCH_ATTEMPTS_EXHAUSTED' AND p.bank_payment_id IS NULL
      AND d.state = 'DONE' AND d.retry_allowed AND d.reconciliation_required;
UPDATE payment.payments SET state = 'OUTCOME_UNKNOWN', failure_code = NULL, revision = revision + 1, updated_at = now()
    WHERE payment_id IN (SELECT payment_id FROM unresolved);
UPDATE payment.dispatch_outbox SET state = 'PENDING', retry_allowed = FALSE, available_at = now(), updated_at = now()
    WHERE payment_id IN (SELECT payment_id FROM unresolved);
INSERT INTO payment.payment_history (payment_id, client_id, from_state, to_state, revision, operation, caller, code, occurred_at)
    SELECT p.payment_id, p.client_id, 'FAILED', p.state, p.revision, 'DISPATCH_UNKNOWN', 'payment-upgrade', 'BANK_OUTCOME_UNKNOWN', p.updated_at
    FROM payment.payments p JOIN unresolved USING (payment_id);
-- For the staff who chase these payments with the bank.
CREATE INDEX payments_unknown_outcome_idx ON payment.payments (updated_at) WHERE state = 'OUTCOME_UNKNOWN';
