-- The scheduled scanner admits up to 1,500 verified equities, and the
-- existing scan services permit bounded requests up to 10,000. V13's 500-row
-- request check rejects a valid scheduled run before any instrument is read.
ALTER TABLE research_scan_run
    DROP CONSTRAINT research_scan_run_requested_limit_check;
ALTER TABLE research_scan_run
    ADD CONSTRAINT research_scan_run_requested_limit_check
    CHECK (requested_limit > 0 AND requested_limit <= 10000);

-- The complete registered strategy set is retained for audit; the original
-- VARCHAR(200) rejects even a modest collection of strategy identifiers.
ALTER TABLE research_scan_run
    ALTER COLUMN strategy_set TYPE TEXT;
