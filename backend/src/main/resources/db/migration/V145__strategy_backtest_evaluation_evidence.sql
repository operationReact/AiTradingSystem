-- Additive: strategy-specific historical evaluation evidence.
-- Existing SMA rows keep their values through defaults; no existing data is rewritten.

-- Scanner strategies have no SMA periods; the SMA-only checks still apply whenever a value is present.
ALTER TABLE paper_backtest_run ALTER COLUMN fast_period DROP NOT NULL;
ALTER TABLE paper_backtest_run ALTER COLUMN slow_period DROP NOT NULL;
ALTER TABLE paper_backtest_run ALTER COLUMN stop_buffer_percent DROP NOT NULL;
ALTER TABLE paper_backtest_run ALTER COLUMN target_risk_reward DROP NOT NULL;

-- Trade exit reasons from the strategy engine: square-off and session-boundary exits are explicit.
DO $$
DECLARE c record;
BEGIN
    FOR c IN
        SELECT conname FROM pg_constraint
        WHERE conrelid = 'paper_backtest_trade'::regclass
          AND contype = 'c'
          AND pg_get_constraintdef(oid) LIKE '%exit_reason%'
    LOOP
        EXECUTE format('ALTER TABLE paper_backtest_trade DROP CONSTRAINT %I', c.conname);
    END LOOP;
END $$;

ALTER TABLE paper_backtest_trade ADD CONSTRAINT ck_paper_backtest_trade_exit_reason CHECK (exit_reason IN (
    'STOP_LOSS','STOP_LOSS_GAP','TAKE_PROFIT','TAKE_PROFIT_GAP','END_OF_PERIOD','AUTO_SQUARE_OFF','SESSION_END'
));

ALTER TABLE paper_backtest_run
    ADD COLUMN strategy_code VARCHAR(64) NOT NULL DEFAULT 'SMA_TREND_VOLUME_V1',
    ADD COLUMN evaluation_engine VARCHAR(40) NOT NULL DEFAULT 'SMA_BACKTEST_ENGINE',
    ADD COLUMN square_off_time VARCHAR(5),
    ADD COLUMN data_source VARCHAR(64),
    ADD COLUMN certification_status VARCHAR(40) NOT NULL DEFAULT 'NOT_EVALUATED',
    ADD COLUMN certification_reasons JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN coverage JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD CONSTRAINT ck_paper_backtest_run_certification CHECK (certification_status IN (
        'NOT_EVALUATED','PRELIMINARY_INSUFFICIENT_COVERAGE','NOT_CERTIFIED','CERTIFIED'
    )),
    ADD CONSTRAINT ck_paper_backtest_run_square_off CHECK (
        square_off_time IS NULL OR square_off_time ~ '^[0-2][0-9]:[0-5][0-9]$'
    );

CREATE INDEX IF NOT EXISTS ix_paper_backtest_run_strategy
    ON paper_backtest_run (strategy_code, interval, created_at DESC);
