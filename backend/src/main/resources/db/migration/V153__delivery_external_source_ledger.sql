-- Provider-validated engineering sources remain distinct from ticket acceptance.
CREATE TABLE trading_delivery_external_source (
    source_id UUID PRIMARY KEY,
    ticket_id VARCHAR(20) NOT NULL REFERENCES trading_delivery_ticket(ticket_id),
    definition_version INTEGER NOT NULL CHECK (definition_version > 0),
    source_kind VARCHAR(40) NOT NULL CHECK (source_kind IN ('GITHUB_MERGED_PR','GITHUB_CI','GITHUB_DEPLOYMENT_WORKFLOW')),
    evidence_ref TEXT NOT NULL,
    revision CHAR(40) NOT NULL CHECK (revision ~ '^[0-9a-f]{40}$'),
    source_recorded_at TIMESTAMPTZ NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CHECK (source_recorded_at <= captured_at)
);
CREATE TRIGGER trg_delivery_external_source_append_only
    BEFORE UPDATE OR DELETE ON trading_delivery_external_source
    FOR EACH ROW EXECUTE FUNCTION trading_delivery_source_provenance_append_only();
CREATE TABLE trading_delivery_github_control (
    id INTEGER PRIMARY KEY CHECK (id=1),
    retry_after TIMESTAMPTZ NOT NULL DEFAULT '-infinity',
    last_checked_at TIMESTAMPTZ,
    status VARCHAR(24) NOT NULL DEFAULT 'NOT_CONNECTED'
        CHECK (status IN ('NOT_CONNECTED','AVAILABLE','UNAVAILABLE','RATE_LIMITED'))
);
INSERT INTO trading_delivery_github_control(id) VALUES(1);
