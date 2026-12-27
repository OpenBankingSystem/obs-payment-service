CREATE TABLE payment.payroll_draft_sources (
    payment_id uuid PRIMARY KEY REFERENCES payment.payments(payment_id) ON DELETE CASCADE,
    client_id uuid NOT NULL,
    workload varchar(200) NOT NULL,
    source_project_id uuid NOT NULL,
    source_run_id uuid NOT NULL,
    source_line_id uuid NOT NULL,
    kind varchar(24) NOT NULL CHECK (kind IN ('PAYROLL_SALARY', 'PAYROLL_PIT', 'PAYROLL_MILITARY', 'PAYROLL_ESV')),
    created_at timestamptz NOT NULL,
    CONSTRAINT payroll_source_unique UNIQUE (client_id, workload, source_project_id, source_run_id, source_line_id, kind)
);
CREATE INDEX payroll_source_owner ON payment.payroll_draft_sources(client_id, workload, payment_id);
