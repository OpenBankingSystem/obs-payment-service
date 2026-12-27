CREATE TABLE payment.backoffice_read_audit (
    event_id UUID PRIMARY KEY DEFAULT uuidv7(),
    employee_id UUID NOT NULL,
    workload VARCHAR(200) NOT NULL,
    operation VARCHAR(32) NOT NULL CHECK (operation IN ('PAYMENTS_LIST', 'PAYMENT_READ', 'PAYMENT_HISTORY')),
    resource_id UUID,
    occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX backoffice_read_audit_employee_time_idx ON payment.backoffice_read_audit (employee_id, occurred_at DESC);
CREATE INDEX payments_created_idx ON payment.payments (created_at DESC, payment_id DESC);
CREATE INDEX payments_state_created_idx ON payment.payments (state, created_at DESC, payment_id DESC);
