-- Reconciles the LIVE intraday equity operator schema (defined by V141) on any
-- database, including one where V141's objects were created out of band.
--
-- Contract:
--   * Additive and non-destructive. No row is changed or deleted.
--   * Every required column must exist with the exact type, length and
--     nullability that V141 defines; otherwise the migration fails with a named
--     error and nothing else is attempted.
--   * Missing named constraints and indexes are added. An added CHECK is
--     validated against existing rows, so incompatible data also fails loudly.

DO $$
DECLARE
    spec text;
    parts text[];
    col record;
BEGIN
    FOREACH spec IN ARRAY ARRAY[
        'live_equity_hosting_attestation|id|uuid|NO|',
        'live_equity_hosting_attestation|broker|character varying|NO|12',
        'live_equity_hosting_attestation|egress_ip|character varying|NO|45',
        'live_equity_hosting_attestation|operator_reference|character varying|NO|200',
        'live_equity_hosting_attestation|attested_at|timestamp with time zone|NO|',
        'live_equity_hosting_attestation|expires_at|timestamp with time zone|NO|',
        'live_equity_hosting_attestation|revoked_at|timestamp with time zone|YES|',
        'live_equity_hosting_attestation|revoked_by_reference|character varying|YES|200',
        'live_equity_order_operator_resolution|order_id|uuid|NO|',
        'live_equity_order_operator_resolution|resolution|character varying|NO|40',
        'live_equity_order_operator_resolution|previous_state|character varying|NO|20',
        'live_equity_order_operator_resolution|operator_reference|character varying|NO|200',
        'live_equity_order_operator_resolution|evidence_reference|character varying|NO|200',
        'live_equity_order_operator_resolution|resolved_at|timestamp with time zone|NO|',
        'customer_live_equity_risk_policy|operator_reference|character varying|NO|200'
    ] LOOP
        parts := string_to_array(spec, '|');
        SELECT c.data_type, c.is_nullable, c.character_maximum_length INTO col
          FROM information_schema.columns c
         WHERE c.table_schema = current_schema()
           AND c.table_name = parts[1] AND c.column_name = parts[2];
        IF NOT FOUND THEN
            RAISE EXCEPTION 'LIVE equity operator schema incompatible: %.% is missing',
                parts[1], parts[2];
        END IF;
        IF col.data_type <> parts[3] OR col.is_nullable <> parts[4]
           OR (parts[5] <> '' AND col.character_maximum_length IS DISTINCT FROM parts[5]::int) THEN
            RAISE EXCEPTION 'LIVE equity operator schema incompatible: %.% is % nullable=% length=%, expected % nullable=% length=%',
                parts[1], parts[2], col.data_type, col.is_nullable, col.character_maximum_length,
                parts[3], parts[4], NULLIF(parts[5], '');
        END IF;
    END LOOP;
END $$;

-- Named window constraint from V141: the attestation expiry must be within 90 days.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conname = 'ck_hosting_attestation_window'
           AND conrelid = 'live_equity_hosting_attestation'::regclass) THEN
        ALTER TABLE live_equity_hosting_attestation
            ADD CONSTRAINT ck_hosting_attestation_window
            CHECK (expires_at > attested_at AND expires_at <= attested_at + INTERVAL '90 days');
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS ix_hosting_attestation_active
    ON live_equity_hosting_attestation(broker, expires_at)
    WHERE revoked_at IS NULL;
