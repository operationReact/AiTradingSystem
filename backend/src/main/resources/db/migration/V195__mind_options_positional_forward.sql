-- Independent PAPER execution receipts for both options horizons, retaining intraday history.
ALTER TABLE mind_option_forward_attempt DROP CONSTRAINT mind_option_forward_attempt_engine_check;
ALTER TABLE mind_option_forward_attempt ADD CONSTRAINT mind_option_forward_attempt_engine_check
  CHECK (engine IN ('OPTIONS_INTRADAY','OPTIONS_POSITIONAL'));
