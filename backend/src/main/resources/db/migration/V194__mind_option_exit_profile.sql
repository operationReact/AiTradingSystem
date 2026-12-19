-- NULL means the original policy; new dedicated intraday baskets carry a frozen version and thresholds.
ALTER TABLE mind_option_paper_basket ADD COLUMN exit_profile VARCHAR(100);
ALTER TABLE mind_option_paper_basket ADD CONSTRAINT mind_option_exit_profile_valid CHECK (
    exit_profile IS NULL OR exit_profile IN (
        'v1:LEGACY:1500:800:1000:500',
        'v1:DIRECTIONAL:1500:800:1000:500',
        'v1:RANGE:1000:700:700:350',
        'v1:EXPANSION:2000:800:1200:600',
        'v1:CROSS_EXPIRY:1000:600:700:350'
    )
);
CREATE FUNCTION mind_option_exit_profile_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.exit_profile IS DISTINCT FROM OLD.exit_profile THEN
        RAISE EXCEPTION 'Option exit profile is immutable';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER mind_option_exit_profile_immutable BEFORE UPDATE OF exit_profile ON mind_option_paper_basket
FOR EACH ROW EXECUTE FUNCTION mind_option_exit_profile_immutable();

CREATE INDEX mind_option_forward_reconciled_receipt_idx ON mind_fno_paper_cycle_event(room_id,user_id,fill_id,action)
WHERE status='FILLED_RECONCILED';
