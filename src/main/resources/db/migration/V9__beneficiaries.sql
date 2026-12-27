-- The company's own directory of recipients. Payments keep their own copy of the requisites.
CREATE TABLE payment.beneficiaries (
    beneficiary_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    label VARCHAR(140),
    type VARCHAR(16) NOT NULL CHECK (type IN ('DOMESTIC','SWIFT')),
    account VARCHAR(34) NOT NULL,
    bic VARCHAR(11) NOT NULL DEFAULT '',
    tax_id VARCHAR(20) NOT NULL DEFAULT '',
    details JSONB NOT NULL CHECK (jsonb_typeof(details) = 'object'),
    search_text TEXT NOT NULL,
    source VARCHAR(16) NOT NULL CHECK (source IN ('MANUAL','PAYMENT')),
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_by UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    requisites_changed_by UUID,
    requisites_changed_at TIMESTAMPTZ,
    deleted_at TIMESTAMPTZ,
    use_count BIGINT NOT NULL DEFAULT 0 CHECK (use_count >= 0),
    last_used_at TIMESTAMPTZ,
    CHECK ((requisites_changed_by IS NULL) = (requisites_changed_at IS NULL))
);
-- One account can serve several recipients, for example a bank's transit account.
CREATE UNIQUE INDEX beneficiaries_identity_idx ON payment.beneficiaries (client_id, account, bic, tax_id) WHERE deleted_at IS NULL;
CREATE INDEX beneficiaries_client_idx ON payment.beneficiaries (client_id, last_used_at DESC NULLS LAST, beneficiary_id DESC) WHERE deleted_at IS NULL;

CREATE TABLE payment.beneficiary_history (
    event_id UUID PRIMARY KEY DEFAULT uuidv7(),
    beneficiary_id UUID NOT NULL REFERENCES payment.beneficiaries (beneficiary_id),
    client_id UUID NOT NULL,
    revision BIGINT NOT NULL,
    operation VARCHAR(16) NOT NULL CHECK (operation IN ('CREATE','UPDATE','DELETE')),
    user_id UUID NOT NULL,
    label VARCHAR(140),
    details JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX beneficiary_history_idx ON payment.beneficiary_history (client_id, beneficiary_id, occurred_at DESC, event_id DESC);
