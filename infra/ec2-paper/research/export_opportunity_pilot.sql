-- Read-only export for the fixed, owner-private ABB regular-session pilot.
-- Run locally against the existing archive; never upload this bundle to CI.
-- Bind owner via psql variable; never place an owner identity in the result.
WITH chosen AS MATERIALIZED (
    SELECT r.id,r.owner_subject,q.isin,q.symbol,q.instrument_id,q.catalogue_version,i.symbol_token,
           e.evaluator_revision
    FROM mind_history_ingestion_run r
    JOIN mind_history_ingestion_replay q ON q.run_id=r.id
    JOIN mind_history_extended_replay e USING(run_id,instrument_id)
    JOIN instrument_master i ON i.instrument_id=q.instrument_id
        AND i.catalogue_version=q.catalogue_version AND i.trading_symbol=q.symbol
        AND i.exchange='NSE'
    WHERE r.owner_subject=:'owner' AND q.symbol='ABB-EQ'
      AND e.cohort_key='PRE_CAS_200_V1' AND e.state='COMPLETE_UNCERTIFIED'
      AND e.evaluation_count=100 AND e.strategy_count=75
    ORDER BY r.created_at DESC LIMIT 1
), days AS MATERIALIZED (
    SELECT day::date AS session_date,row_number() OVER(ORDER BY day) AS seq
    FROM generate_series(DATE '2025-10-07',DATE '2026-07-31',interval '1 day') day
    WHERE extract(isodow FROM day)<6 AND day::date<>DATE '2025-10-21'
      AND NOT EXISTS(SELECT 1 FROM market_holiday h WHERE h.trade_date=day::date AND h.market='NSE_CASH')
), rows AS MATERIALIZED (
    SELECT d.seq,d.session_date,v.candle_time,v.open_price,v.high_price,v.low_price,
           v.close_price,v.volume,v.source,v.fetched_at,
           row_number() OVER(PARTITION BY d.session_date ORDER BY v.candle_time) AS slot
    FROM chosen c JOIN owner_private_upstox_intraday_candle v
      ON v.owner_subject=c.owner_subject AND v.isin=c.isin AND v.trading_symbol=c.symbol
    JOIN owner_private_upstox_intraday_attempt a ON a.owner_subject=v.owner_subject
        AND a.isin=v.isin AND a.session_date=v.session_date AND a.status='SUCCEEDED'
    JOIN days d ON d.session_date=v.session_date
    WHERE v.source='UPSTOX_OWNER_PRIVATE'
), validated AS (
    SELECT session_date FROM rows GROUP BY session_date
    HAVING count(*)=75 AND bool_and(candle_time=
       ((session_date::timestamp+time '09:15') AT TIME ZONE 'Asia/Kolkata')+(slot-1)*interval '5 minutes')
       AND bool_and(fetched_at>=candle_time+interval '5 minutes')
), partitions AS (
    SELECT CASE WHEN seq<=100 THEN 'training' ELSE 'holdout' END AS part,
      min(candle_time) AS first_time,max(candle_time)+interval '5 minutes' AS last_time,
      jsonb_agg(jsonb_build_object('candleTime',candle_time,
        'availableAt',candle_time+interval '5 minutes','fetchedAt',fetched_at,
        'open',open_price,'high',high_price,'low',low_price,'close',close_price,
        'volume',volume,'source',source) ORDER BY candle_time) AS candles
    FROM rows JOIN validated USING(session_date) GROUP BY 1
), checks AS (
    SELECT (SELECT count(*) FROM days)=200 AND (SELECT count(*) FROM validated)=200
       AND (SELECT count(*) FROM rows)=15000 AND (SELECT count(*) FROM chosen)=1 AS valid
)
SELECT jsonb_build_object(
    'contract','mind-private-opportunity-pilot.v1',
    'cohort','PRE_CAS_200_V1','symbol',c.symbol,'evaluatorRevision',c.evaluator_revision,
    'holdoutPreviouslyObserved',true,
    'calendar',jsonb_build_object(
      'training_sessions',(SELECT jsonb_agg(session_date ORDER BY session_date) FROM days WHERE seq<=100),
      'holdout_sessions',(SELECT jsonb_agg(session_date ORDER BY session_date) FROM days WHERE seq>100)),
    'exports',(SELECT jsonb_object_agg(p.part,jsonb_build_object(
      'contractVersion','market-history.v1','generatedAt',now(),'instrumentId',c.instrument_id,
      'exchange','NSE','tradingSymbol',c.symbol,'symbolToken',c.symbol_token,
      'catalogueVersion',c.catalogue_version,'interval','FIVE_MINUTE',
      'fromInclusive',p.first_time,'toExclusive',p.last_time,'dataCutoff',p.last_time,
      'providerSources',jsonb_build_array('UPSTOX_OWNER_PRIVATE'),'candles',p.candles))
      FROM partitions p)
)::text FROM chosen c CROSS JOIN checks WHERE valid;
