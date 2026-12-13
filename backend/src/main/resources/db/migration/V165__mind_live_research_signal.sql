-- Immutable broker-independent observations. Not the executable legacy strategy_signal ledger.
CREATE TABLE mind_live_research_signal (
    signal_id UUID PRIMARY KEY,
    instrument_id BIGINT NOT NULL CHECK (instrument_id > 0),
    catalogue_version UUID NOT NULL,
    exchange VARCHAR(12) NOT NULL,
    trading_symbol VARCHAR(100) NOT NULL,
    strategy_id VARCHAR(32) NOT NULL,
    direction VARCHAR(8) NOT NULL CHECK (direction IN ('LONG','SHORT')),
    candle_interval VARCHAR(24) NOT NULL CHECK (candle_interval = 'FIVE_MINUTE'),
    candle_at TIMESTAMPTZ NOT NULL,
    evaluated_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    reference_price NUMERIC NOT NULL CHECK (reference_price > 0),
    invalidation_price NUMERIC NOT NULL CHECK (invalidation_price > 0),
    target_price NUMERIC NOT NULL CHECK (target_price > 0),
    data_provider VARCHAR(16) NOT NULL CHECK (data_provider IN ('UPSTOX','ANGEL_ONE','FLATTRADE')),
    source_tag VARCHAR(80) NOT NULL,
    source_digest VARCHAR(64) NOT NULL CHECK (source_digest ~ '^[a-f0-9]{64}$'),
    evaluator_revision VARCHAR(64) NOT NULL,
    decision_posture VARCHAR(20) NOT NULL DEFAULT 'RESEARCH_ONLY' CHECK (decision_posture = 'RESEARCH_ONLY'),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(instrument_id,catalogue_version,strategy_id,direction,candle_interval,candle_at),
    CHECK(evaluated_at >= candle_at + INTERVAL '5 minutes' AND evaluated_at < expires_at),
    CHECK(expires_at = candle_at + INTERVAL '10 minutes'),
    CHECK((direction='LONG' AND invalidation_price<reference_price AND target_price>reference_price)
       OR (direction='SHORT' AND invalidation_price>reference_price AND target_price<reference_price))
);
CREATE INDEX mind_live_research_signal_time_idx ON mind_live_research_signal(candle_at DESC);
