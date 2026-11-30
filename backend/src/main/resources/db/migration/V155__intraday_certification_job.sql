-- P02-03 certification-job orchestrator: resumable, idempotent certification jobs that evaluate
-- registered strategies over a chosen dataset by REUSING the existing backtest and walk-forward
-- engines (no duplicate engine). Jobs write dispositions into intraday_strategy_eligibility.
-- No trading authority; no real orders.
CREATE TABLE intraday_certification_job (
    id UUID PRIMARY KEY,
    idempotency_key VARCHAR(120) UNIQUE NOT NULL,
    policy_version VARCHAR(40) NOT NULL,
    dataset VARCHAR(40) NOT NULL,
    interval VARCHAR(20) NOT NULL CHECK (interval IN ('FIVE_MINUTE','ONE_HOUR','ONE_DAY')),
    instrument_id BIGINT NOT NULL,
    date_from DATE NOT NULL,
    date_through DATE NOT NULL,
    max_concurrency INT NOT NULL DEFAULT 1 CHECK (max_concurrency BETWEEN 1 AND 8),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING','RUNNING','COMPLETED','CANCELLED','FAILED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CHECK (date_through >= date_from)
);
CREATE TABLE intraday_certification_job_item (
    job_id UUID NOT NULL REFERENCES intraday_certification_job(id) ON DELETE CASCADE,
    strategy_id VARCHAR(80) NOT NULL,
    strategy_code VARCHAR(80) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING','RUNNING','DONE','BLOCKED','FAILED','CANCELLED')),
    attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    -- The evaluation's own execution state; separate from the certification decision.
    evaluation_status VARCHAR(12) CHECK (evaluation_status IN ('COMPLETED','FAILED','CANCELLED')),
    backtest_result VARCHAR(16) CHECK (backtest_result IN ('PASS','FAIL','BLOCKED')),
    oos_result VARCHAR(16) CHECK (oos_result IN ('PASS','FAIL','BLOCKED')),
    -- Non-CERTIFIED certification state the orchestrator may record; CERTIFIED is a separate decision.
    certification_status VARCHAR(24)
        CHECK (certification_status IN ('POLICY_PENDING','EVIDENCE_INSUFFICIENT','DATA_BLOCKED')),
    eligible_sessions INT CHECK (eligible_sessions >= 0),
    failure_code VARCHAR(80),
    backtest_run_id UUID,
    walkforward_run_id UUID,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (job_id, strategy_id)
);
CREATE INDEX ix_cert_job_item_pending ON intraday_certification_job_item(job_id, status);
