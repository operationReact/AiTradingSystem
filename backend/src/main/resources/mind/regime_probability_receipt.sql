-- Automatic private exploratory model; no order authority or holdout-based fitting.
WITH candidate AS MATERIALIZED (
    SELECT r.id FROM mind_history_ingestion_run r
    WHERE r.owner_subject=?
      AND NOT EXISTS (SELECT 1 FROM mind_statistical_learning_receipt m
                      WHERE m.run_id=r.id AND m.model_key='REGIME_PROBABILITY_V1')
      AND (SELECT count(*) FROM mind_history_extended_replay e
           WHERE e.run_id=r.id AND e.cohort_key='PRE_CAS_200_V1'
             AND e.state='COMPLETE_UNCERTIFIED')>=12
    ORDER BY r.created_at DESC LIMIT 1
), cohort AS MATERIALIZED (
    SELECT e.instrument_id,q.symbol,e.evaluator_revision,e.result_json
    FROM mind_history_extended_replay e
    JOIN mind_history_ingestion_replay q USING(run_id,instrument_id)
    WHERE e.run_id=(SELECT id FROM candidate)
      AND e.cohort_key='PRE_CAS_200_V1'
      AND e.state='COMPLETE_UNCERTIFIED'
      AND e.evaluation_count=100 AND e.strategy_count=75
    ORDER BY e.updated_at,e.instrument_id LIMIT 12
), evaluations AS MATERIALIZED (
    SELECT c.instrument_id,x
    FROM cohort c CROSS JOIN LATERAL jsonb_array_elements(c.result_json->'evaluations') x
), bins AS (
    SELECT x->>'strategyId' AS strategy,x->>'direction' AS direction,
      part, b.key AS regime,(b.value->>'trades')::bigint AS n,
      (b.value->>'wins')::bigint AS wins
    FROM evaluations CROSS JOIN (VALUES ('development'),('holdout')) p(part)
    CROSS JOIN LATERAL jsonb_each(x->(part||'Diagnostics')->'entryRegimes'->'buckets') b
    WHERE x->(part||'Diagnostics')->'entryRegimes'->>'methodology'
        ='SESSION_LOCAL_12_RETURN_EFFICIENCY_VOL_RATIO_INDEPENDENT_WARMUP_V2'
), data AS MATERIALIZED (
    SELECT strategy,direction,part,regime,sum(n) AS n,sum(wins) AS wins
    FROM bins GROUP BY 1,2,3,4
), base AS (
    SELECT strategy,direction,sum(n) AS n,sum(wins) AS wins,
      (sum(wins)+1)/(sum(n)+2) AS p
    FROM data WHERE part='development' GROUP BY 1,2
), global_base AS (
    SELECT (sum(wins)+1)/(sum(n)+2) AS p FROM data WHERE part='development'
), fitted AS (
    SELECT strategy,direction,regime,n,wins,(wins+1)/(n+2) AS p
    FROM data WHERE part='development' AND n>=30
), scored AS (
    SELECT h.n,h.wins,coalesce(f.p,b.p,g.p) AS p,
      coalesce(b.p,g.p) AS base_p,b.p IS NULL AS unseen_strategy
    FROM data h LEFT JOIN base b USING(strategy,direction)
    LEFT JOIN fitted f USING(strategy,direction,regime)
    CROSS JOIN global_base g
    WHERE h.part='holdout'
), checks AS (
    SELECT (SELECT count(*) FROM cohort)=12
      AND (SELECT count(*) FROM evaluations)=1200
      AND (SELECT count(DISTINCT evaluator_revision) FROM cohort)=1
      AND NOT EXISTS(SELECT 1 FROM data WHERE wins<0 OR wins>n OR n<=0)
      AND (SELECT sum(n) FROM data WHERE part='development')>0
      AND (SELECT sum(n) FROM scored)>0
      AND (SELECT sum(n) FROM data WHERE part='development') =
          (SELECT sum((x->'development'->>'trades')::bigint) FROM evaluations)
      AND (SELECT sum(n) FROM scored) =
          (SELECT sum((x->'holdout'->>'trades')::bigint) FROM evaluations) AS valid
), receipt AS (
SELECT jsonb_build_object(
    'contract','mind-regime-probability.v1',
    'status','EXPLORATORY_RESEARCH_ONLY',
    'createdAt',now(),
    'cohort','PRE_CAS_200_V1',
    'cohortInstruments',(SELECT jsonb_agg(symbol ORDER BY symbol) FROM cohort),
    'evaluatorRevision',(SELECT min(evaluator_revision) FROM cohort),
    'trainingRule','Laplace-smoothed development win probability; 30 trades per regime; strategy-direction then global fallback',
    'holdoutPreviouslyObserved',true,
    'promotionAllowed',false,
    'capitalAuthority',false,
    'trainingTrades',(SELECT sum(n) FROM data WHERE part='development'),
    'holdoutTrades',(SELECT sum(n) FROM scored),
    'globalFallbackProbability',(SELECT p FROM global_base),
    'holdoutTradesWithUnseenStrategy',coalesce((SELECT sum(n) FROM scored WHERE unseen_strategy),0),
    'regimeParameters',coalesce((SELECT jsonb_agg(to_jsonb(f) ORDER BY strategy,direction,regime) FROM fitted f),'[]'::jsonb),
    'fallbackParameters',coalesce((SELECT jsonb_agg(to_jsonb(b) ORDER BY strategy,direction) FROM base b),'[]'::jsonb),
    'holdoutBrier',(SELECT sum(wins*power(1-p,2)+(n-wins)*power(p,2))/nullif(sum(n),0) FROM scored),
    'baselineBrier',(SELECT sum(wins*power(1-base_p,2)+(n-wins)*power(base_p,2))/nullif(sum(n),0) FROM scored)
) AS payload FROM checks WHERE valid
)
INSERT INTO mind_statistical_learning_receipt(run_id,model_key,receipt_json,receipt_sha256)
SELECT candidate.id,'REGIME_PROBABILITY_V1',receipt.payload,
       encode(sha256(convert_to(receipt.payload::text,'UTF8')),'hex')
FROM candidate CROSS JOIN receipt
ON CONFLICT (run_id,model_key) DO NOTHING;
