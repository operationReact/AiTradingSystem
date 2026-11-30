-- Correct the P02-06 model non-destructively: separate EVALUATION execution from the CERTIFICATION
-- decision. A completed backtest is only an evaluation; alone it never certifies and never makes a
-- strategy executable. CERTIFIED is a deliberate, versioned owner/operator decision.
--
-- This migration is backward-compatible: it preserves all existing rows (strategy identities,
-- evidence_refs, evaluated_at, audit) and works on both empty and populated databases. It does NOT
-- modify V154; it only ALTERs the table V154 created.

-- 1. New columns (idempotent-safe with IF NOT EXISTS).
ALTER TABLE intraday_strategy_eligibility
    ADD COLUMN IF NOT EXISTS evaluation_status VARCHAR(12) NOT NULL DEFAULT 'PENDING',
    ADD COLUMN IF NOT EXISTS certified_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS certified_by VARCHAR(120);

-- 2. Drop any existing CHECK constraints that reference the columns whose domains change, by
--    definition (name-independent, so it is robust to Postgres auto-generated constraint names).
DO $$
DECLARE c record;
BEGIN
    FOR c IN
        SELECT conname FROM pg_constraint
         WHERE conrelid = 'intraday_strategy_eligibility'::regclass AND contype = 'c'
           AND pg_get_constraintdef(oid) ~ '(certification_status|evaluation_status|paper_ready|live_ready)'
    LOOP
        EXECUTE 'ALTER TABLE intraday_strategy_eligibility DROP CONSTRAINT ' || quote_ident(c.conname);
    END LOOP;
END$$;

-- 3. Widen certification_status to hold the longest new state, then migrate legacy values safely.
ALTER TABLE intraday_strategy_eligibility ALTER COLUMN certification_status TYPE VARCHAR(28);
ALTER TABLE intraday_strategy_eligibility ALTER COLUMN certification_status SET DEFAULT 'NOT_CERTIFIED';
UPDATE intraday_strategy_eligibility SET
    evaluation_status = CASE certification_status
        WHEN 'EVALUATING' THEN 'RUNNING'
        WHEN 'PASS' THEN 'COMPLETED'
        WHEN 'FAIL' THEN 'COMPLETED'
        WHEN 'BLOCKED' THEN 'FAILED'
        -- An expired record that already carries a backtest actually ran; only a bare record is PENDING.
        WHEN 'EXPIRED' THEN CASE WHEN backtest_result IS NOT NULL THEN 'COMPLETED' ELSE 'PENDING' END
        ELSE 'PENDING' END,
    certification_status = CASE certification_status
        WHEN 'NOT_EVALUATED' THEN 'NOT_CERTIFIED'
        WHEN 'EVALUATING' THEN 'NOT_CERTIFIED'
        WHEN 'PASS' THEN 'POLICY_PENDING'          -- a completed evaluation is NOT certified
        WHEN 'FAIL' THEN 'REJECTED'
        WHEN 'BLOCKED' THEN 'DATA_BLOCKED'
        WHEN 'EXPIRED' THEN 'EXPIRED'
        ELSE 'NOT_CERTIFIED' END;
-- Legacy rows could have set paper/live readiness off the old PASS meaning; recertification required.
UPDATE intraday_strategy_eligibility SET paper_ready = FALSE, live_ready = FALSE
 WHERE certification_status <> 'CERTIFIED';

-- 4. Re-add the corrected constraints (named, so later migrations can reference them).
ALTER TABLE intraday_strategy_eligibility
    ADD CONSTRAINT intraday_eligibility_evaluation_status_check
        CHECK (evaluation_status IN ('PENDING','RUNNING','COMPLETED','FAILED','CANCELLED')),
    ADD CONSTRAINT intraday_eligibility_certification_status_check
        CHECK (certification_status IN ('NOT_CERTIFIED','POLICY_PENDING','DATA_BLOCKED',
            'EVIDENCE_INSUFFICIENT','CERTIFIED','REJECTED','EXPIRED','RECERTIFICATION_REQUIRED')),
    ADD CONSTRAINT intraday_eligibility_paper_requires_certified
        CHECK (NOT paper_ready OR certification_status = 'CERTIFIED'),
    ADD CONSTRAINT intraday_eligibility_live_requires_paper
        CHECK (NOT live_ready OR (certification_status = 'CERTIFIED' AND paper_ready));

-- 5. Recreate the scope index (definition unchanged; certification_status now widened).
DROP INDEX IF EXISTS ix_intraday_eligibility_scope;
CREATE INDEX ix_intraday_eligibility_scope
    ON intraday_strategy_eligibility(intraday_in_scope, certification_status);
