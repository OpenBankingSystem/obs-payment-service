-- Prior versions only stored a reference for payments held for review.
-- Other legacy rows are resolved by the risk service using the immutable instruction.
ALTER TABLE payment.dispatch_outbox
    ADD COLUMN assessment_id UUID,
    ADD COLUMN reconciliation_required BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE payment.dispatch_outbox d SET assessment_id = r.assessment_id
FROM payment.risk_reviews r WHERE d.payment_id = r.payment_id AND d.state <> 'DONE';

-- A manual retry resets attempts, so include payments that have previously left QUEUED.
UPDATE payment.dispatch_outbox d SET reconciliation_required = TRUE
WHERE d.retry_allowed OR d.state = 'LEASED' OR (d.state = 'PENDING' AND
    (d.attempts > 0 OR EXISTS (SELECT 1 FROM payment.payment_history h
      WHERE h.payment_id = d.payment_id AND (h.to_state = 'SENDING' OR h.operation = 'RETRY'))));
