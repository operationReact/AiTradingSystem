-- Immutable per-observation research legs; no order authorization or account data.
ALTER TABLE mind_engine_observation ADD COLUMN option_plan jsonb;
ALTER TABLE mind_engine_observation ADD CONSTRAINT mind_option_plan_object
 CHECK (option_plan IS NULL OR (engine IN ('OPTIONS_INTRADAY','OPTIONS_POSITIONAL')
 AND status='RESEARCH_CANDIDATE' AND jsonb_typeof(option_plan)='object'));
CREATE INDEX mind_engine_observation_identity_idx ON mind_engine_observation(engine,symbol,strategy,evaluated_at DESC);
