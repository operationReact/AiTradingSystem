-- Owner-private bulk history; no shared market data promotion, orders or certification.
CREATE TABLE mind_history_ingestion_run (
    id UUID PRIMARY KEY,
    owner_subject VARCHAR(200) NOT NULL,
    date_from DATE NOT NULL,
    date_through DATE NOT NULL,
    roster_digest VARCHAR(64) NOT NULL,
    status VARCHAR(24) NOT NULL CHECK(status IN ('RUNNING','COMPLETE','PARTIAL','PAUSED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(owner_subject,date_from,date_through)
);
CREATE TABLE mind_history_ingestion_window (
    run_id UUID NOT NULL REFERENCES mind_history_ingestion_run(id),
    instrument_id BIGINT NOT NULL,
    symbol VARCHAR(100) NOT NULL,
    isin VARCHAR(12) NOT NULL,
    catalogue_version UUID NOT NULL,
    date_from DATE NOT NULL,
    date_through DATE NOT NULL,
    state VARCHAR(24) NOT NULL CHECK(state IN ('QUEUED','DOWNLOADING','VALIDATING','STORING','STORED','INCOMPLETE','RETRY','FAILED')),
    attempts INTEGER NOT NULL DEFAULT 0,
    expected_sessions INTEGER NOT NULL DEFAULT 0,
    stored_sessions INTEGER NOT NULL DEFAULT 0,
    stored_candles INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    reason VARCHAR(80),
    PRIMARY KEY(run_id,instrument_id,date_from)
);
CREATE INDEX mind_history_ingestion_claim ON mind_history_ingestion_window(run_id,state,available_at,date_from DESC);
CREATE TABLE mind_history_ingestion_request (
    run_id UUID NOT NULL REFERENCES mind_history_ingestion_run(id),
    requested_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX mind_history_ingestion_rate ON mind_history_ingestion_request(run_id,requested_at);

-- One fixed 80-session preliminary replay per verified symbol, never certification.
CREATE TABLE mind_history_ingestion_replay (
    run_id UUID NOT NULL REFERENCES mind_history_ingestion_run(id),
    instrument_id BIGINT NOT NULL,
    symbol VARCHAR(100) NOT NULL,
    isin VARCHAR(12) NOT NULL,
    catalogue_version UUID NOT NULL,
    state VARCHAR(24) NOT NULL CHECK(state IN ('WAITING_DATA','RUNNING','COMPLETE_UNCERTIFIED','FAILED')),
    date_from DATE,
    date_through DATE,
    evaluator_revision VARCHAR(40),
    result_json JSONB,
    evaluation_count INTEGER NOT NULL DEFAULT 0,
    strategy_count INTEGER NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY(run_id,instrument_id)
);
