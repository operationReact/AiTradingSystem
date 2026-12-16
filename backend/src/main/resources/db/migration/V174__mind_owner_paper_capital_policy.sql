-- Explicit owner-approved PAPER capital policy. No default or seeded approval.
-- The active global policy must match the exact version approved by the owner.
CREATE TABLE mind_owner_paper_capital_policy (
    owner_id UUID PRIMARY KEY REFERENCES app_user(id) ON DELETE RESTRICT,
    risk_policy_id UUID NOT NULL REFERENCES risk_policy_config(id) ON DELETE RESTRICT,
    risk_policy_version INTEGER NOT NULL CHECK (risk_policy_version>0),
    max_account_gross_paise BIGINT NOT NULL CHECK (max_account_gross_paise>0),
    max_sector_percent NUMERIC(7,4) NOT NULL CHECK (max_sector_percent>0 AND max_sector_percent<=100),
    approved_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    CHECK (revoked_at IS NULL OR revoked_at>=approved_at)
);
