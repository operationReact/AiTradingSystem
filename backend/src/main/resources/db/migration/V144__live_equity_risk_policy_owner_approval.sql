-- Owner approval gate for the account-wide LIVE intraday risk policy.
--
-- A policy row is not usable for LIVE claims until an approval is recorded.
-- Every existing row (including any interim operator-set row) becomes PENDING,
-- so it cannot authorize an order. Changing a policy's values resets it to
-- PENDING in the operator service. The database enforces that an APPROVED row
-- carries an approval reference and timestamp.
--
-- policy_version lets an approval apply to the exact values the owner reviewed:
-- a concurrent value change bumps the version, so a stale approval matches no row.

-- Additive and non-destructive: no existing value is changed or removed.

ALTER TABLE customer_live_equity_risk_policy
    ADD COLUMN approval_status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (approval_status IN ('PENDING', 'APPROVED')),
    ADD COLUMN approval_reference VARCHAR(200),
    ADD COLUMN approved_at TIMESTAMPTZ,
    -- Incremented by every write to the values. An approval names the version the
    -- owner reviewed and is applied only if that exact version is still stored.
    ADD COLUMN policy_version BIGINT NOT NULL DEFAULT 1 CHECK (policy_version >= 1);

ALTER TABLE customer_live_equity_risk_policy
    ADD CONSTRAINT ck_risk_policy_approval_evidence CHECK (
        approval_status = 'PENDING'
        OR (approval_reference IS NOT NULL
            AND length(btrim(approval_reference)) > 0
            AND approved_at IS NOT NULL));

COMMENT ON COLUMN customer_live_equity_risk_policy.approval_status IS
    'PENDING until an owner approval reference is recorded; only APPROVED rows authorize LIVE claims.';
