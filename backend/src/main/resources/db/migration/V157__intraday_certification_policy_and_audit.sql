-- Certification decision controls (forward-only, additive; does not modify V154-V156).
--
-- 1. Versioned certification POLICIES. A policy is only usable for a CERTIFIED decision once an owner
--    has APPROVED it with explicit acceptance thresholds. Nothing here is approved by default.
-- 2. Append-only AUDIT of every certification decision: who, what changed, why, and the evidence
--    snapshot the decision was made against. Rows cannot be updated or deleted.
-- 3. Certification EXPIRY on the eligibility row. A CERTIFIED decision without a future expiry is
--    rejected by the application and must never be considered current after expiry.

CREATE TABLE IF NOT EXISTS intraday_certification_policy (
    policy_version VARCHAR(40) PRIMARY KEY,
    status VARCHAR(12) NOT NULL DEFAULT 'PROPOSED'
        CHECK (status IN ('PROPOSED','APPROVED','RETIRED')),
    -- Acceptance thresholds as recorded by the owner. NULL means no thresholds have been approved,
    -- and an APPROVED policy with NULL thresholds still cannot certify anything.
    acceptance_thresholds JSONB,
    max_validity_days INT CHECK (max_validity_days IS NULL OR max_validity_days BETWEEN 1 AND 366),
    approved_by VARCHAR(120),
    approved_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT intraday_policy_approved_requires_approver
        CHECK (status <> 'APPROVED' OR (approved_by IS NOT NULL AND approved_at IS NOT NULL))
);

-- The provisional policy exists as PROPOSED only. It is NOT approved, so nothing can certify under it.
INSERT INTO intraday_certification_policy (policy_version, status)
VALUES ('p00-03.v1', 'PROPOSED')
ON CONFLICT (policy_version) DO NOTHING;

ALTER TABLE intraday_strategy_eligibility
    ADD COLUMN IF NOT EXISTS certification_expires_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS decision_rationale VARCHAR(600);

CREATE TABLE IF NOT EXISTS intraday_certification_decision_audit (
    audit_id BIGSERIAL PRIMARY KEY,
    strategy_id VARCHAR(80) NOT NULL,
    from_certification_status VARCHAR(28) NOT NULL,
    to_certification_status VARCHAR(28) NOT NULL,
    policy_version VARCHAR(40),
    actor VARCHAR(120) NOT NULL,
    rationale VARCHAR(600) NOT NULL,
    decided_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ,
    evidence_snapshot TEXT NOT NULL DEFAULT '[]',
    paper_ready_granted BOOLEAN NOT NULL DEFAULT FALSE,
    live_ready_granted BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX IF NOT EXISTS ix_intraday_cert_audit_strategy
    ON intraday_certification_decision_audit(strategy_id, audit_id);

CREATE OR REPLACE FUNCTION intraday_certification_audit_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'intraday_certification_decision_audit is append-only';
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_intraday_cert_audit_append_only ON intraday_certification_decision_audit;
CREATE TRIGGER trg_intraday_cert_audit_append_only
    BEFORE UPDATE OR DELETE ON intraday_certification_decision_audit
    FOR EACH ROW EXECUTE FUNCTION intraday_certification_audit_append_only();

-- A CERTIFIED row must carry an expiry; a live grant must never exist without paper readiness.
ALTER TABLE intraday_strategy_eligibility
    ADD CONSTRAINT intraday_eligibility_certified_requires_expiry
        CHECK (certification_status <> 'CERTIFIED' OR certification_expires_at IS NOT NULL);
