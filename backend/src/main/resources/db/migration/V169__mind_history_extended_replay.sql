-- Separate 200-session research results; do not replace the original 80-session evidence.
CREATE TABLE mind_history_extended_replay (
    run_id UUID NOT NULL,
    instrument_id BIGINT NOT NULL,
    cohort_key VARCHAR(40) NOT NULL CHECK (cohort_key = 'PRE_CAS_200_V1'),
    date_from DATE NOT NULL,
    date_through DATE NOT NULL,
    development_sessions INTEGER NOT NULL CHECK (development_sessions = 100),
    holdout_sessions INTEGER NOT NULL CHECK (holdout_sessions = 100),
    state VARCHAR(24) NOT NULL CHECK (state IN ('QUEUED','RUNNING','COMPLETE_UNCERTIFIED','INCOMPLETE_DATA','FAILED')),
    evaluator_revision VARCHAR(40),
    claim_token UUID,
    result_json JSONB,
    evaluation_count INTEGER NOT NULL DEFAULT 0,
    strategy_count INTEGER NOT NULL DEFAULT 0,
    reason VARCHAR(80),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY(run_id,instrument_id,cohort_key),
    FOREIGN KEY(run_id,instrument_id) REFERENCES mind_history_ingestion_replay(run_id,instrument_id),
    CHECK (state <> 'COMPLETE_UNCERTIFIED' OR
        (result_json IS NOT NULL AND evaluation_count=100 AND strategy_count=75 AND evaluator_revision IS NOT NULL))
);
CREATE INDEX mind_history_extended_replay_claim ON mind_history_extended_replay(state,updated_at);
