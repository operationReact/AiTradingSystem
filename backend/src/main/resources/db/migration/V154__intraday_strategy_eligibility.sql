-- P02-06 strategy eligibility registry.
-- Durable per-strategy eligibility for the Intraday certification workstream. Definitions
-- (horizons, data requirements, data readiness) are seeded from the committed provisional
-- classification; evaluation fields (backtest/OOS/certification) are written only by the
-- P02-03 certification orchestrator. This registry gates executable trading decisions: an
-- uncertified or ineligible strategy is never executable. Research-only visibility is unrestricted.
-- Counts are derived from rows, never hardcoded.
CREATE TABLE intraday_strategy_eligibility (
    strategy_id VARCHAR(80) PRIMARY KEY,
    name VARCHAR(200) NOT NULL,
    family VARCHAR(120) NOT NULL,
    asset_class VARCHAR(20) NOT NULL CHECK (asset_class IN ('EQUITY','DERIVATIVES')),
    -- CSV of INTRADAY/SWING/DELIVERY/LONG_TERM; a strategy may support several.
    trading_horizons VARCHAR(80) NOT NULL,
    intraday_in_scope BOOLEAN NOT NULL,
    -- Why intraday-feasible or not, from the classification: ELIGIBLE_PROPOSED,
    -- INTRADAY_HORIZON_BUT_DATA_BLOCKED, NOT_INTRADAY, UNRESOLVED.
    intraday_classification VARCHAR(48) NOT NULL,
    implementation_status VARCHAR(24) NOT NULL,
    data_requirements VARCHAR(400) NOT NULL DEFAULT '',
    data_readiness VARCHAR(12) NOT NULL DEFAULT 'UNKNOWN'
        CHECK (data_readiness IN ('READY','BLOCKED','UNKNOWN')),
    certification_policy_version VARCHAR(40),
    backtest_result VARCHAR(16) CHECK (backtest_result IN ('PASS','FAIL','BLOCKED')),
    oos_result VARCHAR(16) CHECK (oos_result IN ('PASS','FAIL','BLOCKED')),
    certification_status VARCHAR(16) NOT NULL DEFAULT 'NOT_EVALUATED'
        CHECK (certification_status IN ('NOT_EVALUATED','EVALUATING','PASS','FAIL','BLOCKED','EXPIRED')),
    paper_ready BOOLEAN NOT NULL DEFAULT FALSE,
    live_ready BOOLEAN NOT NULL DEFAULT FALSE,
    blocking_reasons VARCHAR(600) NOT NULL DEFAULT '',
    evidence_refs TEXT NOT NULL DEFAULT '[]',
    definition_version INT NOT NULL DEFAULT 1 CHECK (definition_version > 0),
    seeded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    evaluated_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    -- LIVE readiness can never be true unless certification passed and paper is ready.
    CHECK (NOT live_ready OR (certification_status = 'PASS' AND paper_ready)),
    -- Paper readiness requires a passed certification evaluation.
    CHECK (NOT paper_ready OR certification_status = 'PASS')
);
CREATE INDEX ix_intraday_eligibility_scope
    ON intraday_strategy_eligibility(intraday_in_scope, certification_status);
