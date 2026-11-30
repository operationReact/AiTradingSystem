-- Preserve the source clock independently from the time of delivery ingestion.
-- No acceptance is seeded; corrections require a new append-only receipt.
CREATE TABLE trading_delivery_source_provenance (
    receipt_sequence BIGINT PRIMARY KEY REFERENCES trading_delivery_event(sequence_id),
    adapter_version VARCHAR(64) NOT NULL,
    source_id UUID NOT NULL,
    source_recorded_at TIMESTAMPTZ NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CHECK (source_recorded_at <= captured_at)
);
CREATE FUNCTION trading_delivery_source_provenance_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Delivery source provenance is append-only';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_delivery_source_provenance_append_only
    BEFORE UPDATE OR DELETE ON trading_delivery_source_provenance
    FOR EACH ROW EXECUTE FUNCTION trading_delivery_source_provenance_append_only();
