-- Independent analysis receipts. No wallet, order, fill, exposure or execution mode fields.
CREATE TABLE mind_option_analysis_receipt (
    horizon VARCHAR(12) NOT NULL CHECK(horizon IN ('INTRADAY','POSITIONAL')),
    cycle_at TIMESTAMPTZ NOT NULL,
    evaluated_at TIMESTAMPTZ NOT NULL,
    underlying VARCHAR(100) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK(status IN ('RESEARCH_CANDIDATE','NO_TRADE','BLOCKED')),
    signal VARCHAR(32) NOT NULL CHECK(signal IN ('BUY_CALL_RESEARCH','BUY_PUT_RESEARCH','NO_TRADE')),
    reason_code VARCHAR(100) NOT NULL,
    strategy_id VARCHAR(80),
    candle_source VARCHAR(80),
    completed_bars INTEGER NOT NULL CHECK(completed_bars>=0),
    bar_at TIMESTAMPTZ,
    PRIMARY KEY(horizon,cycle_at),
    CHECK(evaluated_at>=cycle_at),
    CHECK((status='RESEARCH_CANDIDATE' AND signal<>'NO_TRADE' AND strategy_id IS NOT NULL AND bar_at IS NOT NULL)
        OR (status<>'RESEARCH_CANDIDATE' AND signal='NO_TRADE' AND strategy_id IS NULL))
);
CREATE INDEX mind_option_analysis_time_idx ON mind_option_analysis_receipt(evaluated_at DESC);
