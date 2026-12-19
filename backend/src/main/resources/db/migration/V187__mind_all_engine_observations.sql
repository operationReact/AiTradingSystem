-- Independent strategy assessments; no account, order, exposure or balance fields.
CREATE TABLE mind_engine_observation (
    engine VARCHAR(32) NOT NULL CHECK(engine IN ('OPTIONS_INTRADAY','OPTIONS_POSITIONAL','FUTURES_INTRADAY','FUTURES_POSITIONAL','MULTIBAGGER')),
    cycle_at TIMESTAMPTZ NOT NULL,
    evaluated_at TIMESTAMPTZ NOT NULL,
    symbol VARCHAR(120) NOT NULL,
    strategy VARCHAR(80) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK(status IN ('RESEARCH_CANDIDATE','NO_TRADE','BLOCKED')),
    signal VARCHAR(64) NOT NULL,
    reason TEXT NOT NULL CHECK(length(reason)<=2000),
    source VARCHAR(80),
    bar_at TIMESTAMPTZ,
    revision VARCHAR(80) NOT NULL,
    PRIMARY KEY(engine,cycle_at,symbol,strategy)
);
CREATE INDEX mind_engine_observation_time_idx ON mind_engine_observation(engine,evaluated_at DESC);
CREATE INDEX research_scan_daily_observation_idx ON research_scan_outcome(recorded_at DESC);
CREATE VIEW mind_analysis_observations AS
 SELECT 'EQUITY_INTRADAY'::varchar AS engine,evaluated_at,trading_symbol AS symbol,strategy_id AS strategy,
  'RESEARCH_CANDIDATE'::varchar AS status,direction AS signal,'STRATEGY_OBSERVATION_RECORDED'::text AS reason,
  data_provider AS source,candle_at AS bar_at,expires_at,evaluator_revision AS revision
 FROM mind_live_research_signal WHERE decision_posture='RESEARCH_ONLY'
 UNION ALL
 SELECT ('OPTIONS_'||horizon)::varchar,evaluated_at,underlying,strategy_id,status,signal,reason_code,candle_source,bar_at,NULL,NULL
 FROM mind_option_analysis_receipt
 UNION ALL
 SELECT CASE WHEN o.strategy LIKE 'POSITIONAL_%' THEN 'EQUITY_POSITIONAL' ELSE 'EQUITY_SWING' END,
  o.recorded_at,COALESCE(i.trading_symbol,'Instrument '||o.instrument_id),o.strategy,
  CASE o.outcome WHEN 'CANDIDATE' THEN 'RESEARCH_CANDIDATE' WHEN 'NO_SIGNAL' THEN 'NO_TRADE' ELSE 'BLOCKED' END,
  CASE o.outcome WHEN 'CANDIDATE' THEN 'LONG_RESEARCH' ELSE 'NONE' END,
  COALESCE(c.reasons,o.reason_code),'STORED_DAILY_CANDLES',o.data_cutoff_at,NULL,NULL
 FROM research_scan_outcome o JOIN research_scan_run r ON r.id=o.scan_run_id AND r.interval='ONE_DAY'
 LEFT JOIN instrument_master i ON i.instrument_id=o.instrument_id
 LEFT JOIN research_scan_candidate c ON c.scan_run_id=o.scan_run_id AND c.instrument_id=o.instrument_id
   AND c.strategy=o.strategy AND c.signal_candle_time=o.data_cutoff_at
 WHERE r.status NOT IN ('RUNNING','FAILED')
 UNION ALL
 SELECT engine,evaluated_at,symbol,strategy,status,signal,reason,source,bar_at,NULL,revision
 FROM mind_engine_observation;
