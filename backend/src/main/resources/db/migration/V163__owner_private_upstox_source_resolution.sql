-- Persist acquisition resolution on the atomic successful session claim.
ALTER TABLE owner_private_upstox_intraday_attempt ADD COLUMN source_interval_minutes SMALLINT;
-- All successful sessions before this migration came from native five-minute requests.
UPDATE owner_private_upstox_intraday_attempt SET source_interval_minutes=5 WHERE status='SUCCEEDED';
ALTER TABLE owner_private_upstox_intraday_attempt ADD CONSTRAINT owner_private_upstox_attempt_resolution CHECK ((status='SUCCEEDED' AND (source_interval_minutes IS NULL OR source_interval_minutes IN (1,5))) OR (status<>'SUCCEEDED' AND source_interval_minutes IS NULL));

-- A NULL resolution on a future success is unknown, permitted for rollback compatibility.
