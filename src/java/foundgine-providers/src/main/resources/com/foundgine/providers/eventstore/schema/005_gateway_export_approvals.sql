-- Export approvals. The plan payload is encoded/encrypted by the host-supplied codec and never changes; only the
-- state, version and approver columns do. Evidence is append-only. Anyone who can write to these tables directly
-- (or disable the triggers) can forge an approval, so grant the application role no more than it needs.
CREATE TABLE IF NOT EXISTS foundgine_gateway_export_approvals
(
    handle_digest varchar(64) PRIMARY KEY,
    export_id varchar(64) NOT NULL,
    state varchar(16) NOT NULL,
    version bigint NOT NULL,
    requested_by varchar(200) NOT NULL,
    tenant_id varchar(200) NULL,
    approved_by varchar(200) NULL,
    approved_at timestamptz NULL,
    expires_at timestamptz NOT NULL,
    plan_fingerprint varchar(256) NOT NULL,
    plan_payload text NOT NULL,
    CONSTRAINT ck_foundgine_export_digest CHECK (handle_digest ~ '^[0-9A-F]{64}$'),
    CONSTRAINT ck_foundgine_export_state CHECK (state IN ('Pending','Approved','Rejected','Revoked','Consumed')),
    CONSTRAINT ck_foundgine_export_independent CHECK (approved_by IS NULL OR approved_by <> requested_by)
);
CREATE INDEX IF NOT EXISTS ix_foundgine_gateway_export_approvals_expiry
    ON foundgine_gateway_export_approvals(expires_at);

CREATE TABLE IF NOT EXISTS foundgine_gateway_export_evidence
(
    event_id varchar(32) PRIMARY KEY,
    export_id varchar(64) NULL,
    event_type varchar(64) NOT NULL,
    subject varchar(200) NOT NULL,
    requested_by varchar(200) NULL,
    tenant_id varchar(200) NULL,
    plan_fingerprint varchar(256) NOT NULL,
    occurred_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_foundgine_gateway_export_evidence_export
    ON foundgine_gateway_export_evidence(export_id, occurred_at);

CREATE OR REPLACE FUNCTION foundgine_reject_evidence_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Export evidence is append-only.';
END $$;
CREATE OR REPLACE TRIGGER tr_foundgine_export_evidence_rows
    BEFORE UPDATE OR DELETE ON foundgine_gateway_export_evidence
    FOR EACH ROW EXECUTE FUNCTION foundgine_reject_evidence_change();
CREATE OR REPLACE TRIGGER tr_foundgine_export_evidence_truncate
    BEFORE TRUNCATE ON foundgine_gateway_export_evidence
    FOR EACH STATEMENT EXECUTE FUNCTION foundgine_reject_evidence_change();
