-- Reconciles the LIVE intraday equity operator schema defined by V141.
--
-- Contract:
--   * Additive and non-destructive. No row is changed or deleted and no
--     existing constraint, index or default is dropped or replaced.
--   * Every required column must exist with the exact type, length and
--     nullability V141 defines; an incompatible definition fails the migration
--     with a named error before anything else is attempted.
--   * Missing defaults, keys, foreign keys, named CHECK constraints and indexes
--     are added. An added constraint is validated against existing rows, so
--     incompatible data also fails loudly instead of being hidden.
--   * On a database built from main through V141 (including production, whose
--     operator schema matches V141 exactly) every step below is a no-op.

-- 1. Column shape: name, type, length, nullability.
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
        'customer_live_equity_risk_policy|user_id|uuid|NO|',
        'customer_live_equity_risk_policy|operator_reference|character varying|NO|200',
        'customer_live_equity_risk_policy|max_account_intraday_buy_inr|bigint|NO|',
        'customer_live_equity_risk_policy|max_order_value_inr|bigint|NO|',
        'customer_live_equity_risk_policy|max_order_quantity|integer|NO|',
        'customer_live_equity_risk_policy|daily_realized_loss_limit_inr|bigint|NO|'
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

-- 2. Defaults that V141 defines. A missing default is restored; an existing
--    different default is reported, never overwritten.
DO $$
DECLARE
    spec text;
    parts text[];
    current_default text;
BEGIN
    FOREACH spec IN ARRAY ARRAY[
        'live_equity_hosting_attestation|attested_at|now()',
        'live_equity_order_operator_resolution|resolved_at|now()',
        'customer_live_equity_risk_policy|operator_reference|''UNATTRIBUTED''::character varying'
    ] LOOP
        parts := string_to_array(spec, '|');
        SELECT column_default INTO current_default FROM information_schema.columns
         WHERE table_schema = current_schema() AND table_name = parts[1] AND column_name = parts[2];
        IF current_default IS NULL THEN
            EXECUTE format('ALTER TABLE %I ALTER COLUMN %I SET DEFAULT %s', parts[1], parts[2], parts[3]);
        ELSIF current_default NOT LIKE '%' || replace(replace(parts[3], '''', ''), '::character varying', '') || '%' THEN
            RAISE EXCEPTION 'LIVE equity operator schema incompatible: %.% default is %, expected %',
                parts[1], parts[2], current_default, parts[3];
        END IF;
    END LOOP;
END $$;

-- 3. Primary keys and foreign keys.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'live_equity_hosting_attestation'::regclass AND contype = 'p') THEN
        ALTER TABLE live_equity_hosting_attestation ADD CONSTRAINT live_equity_hosting_attestation_pkey PRIMARY KEY (id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'live_equity_order_operator_resolution'::regclass AND contype = 'p') THEN
        ALTER TABLE live_equity_order_operator_resolution ADD CONSTRAINT live_equity_order_operator_resolution_pkey PRIMARY KEY (order_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'customer_live_equity_risk_policy'::regclass AND contype = 'p') THEN
        ALTER TABLE customer_live_equity_risk_policy ADD CONSTRAINT customer_live_equity_risk_policy_pkey PRIMARY KEY (user_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'live_equity_order_operator_resolution'::regclass AND contype = 'f') THEN
        ALTER TABLE live_equity_order_operator_resolution
            ADD CONSTRAINT live_equity_order_operator_resolution_order_id_fkey
            FOREIGN KEY (order_id) REFERENCES customer_live_equity_order(id) ON DELETE RESTRICT;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'customer_live_equity_risk_policy'::regclass AND contype = 'f') THEN
        ALTER TABLE customer_live_equity_risk_policy
            ADD CONSTRAINT customer_live_equity_risk_policy_user_id_fkey
            FOREIGN KEY (user_id) REFERENCES app_user(id) ON DELETE CASCADE;
    END IF;
END $$;

-- 4. Named CHECK constraints from V141. Added only when absent by name.
DO $$
DECLARE
    spec text;
    parts text[];
BEGIN
    FOREACH spec IN ARRAY ARRAY[
        'live_equity_hosting_attestation|ck_hosting_attestation_window|CHECK (expires_at > attested_at AND expires_at <= attested_at + INTERVAL ''90 days'')',
        'live_equity_hosting_attestation|live_equity_hosting_attestation_broker_check|CHECK (broker IN (''ANGEL_ONE'',''UPSTOX''))',
        'live_equity_hosting_attestation|live_equity_hosting_attestation_operator_reference_check|CHECK (length(btrim(operator_reference)) > 0)',
        'live_equity_order_operator_resolution|live_equity_order_operator_resolution_resolution_check|CHECK (resolution IN (''CONFIRMED_NOT_PLACED''))',
        'live_equity_order_operator_resolution|live_equity_order_operator_resolution_previous_state_check|CHECK (previous_state IN (''SUBMITTING'',''UNKNOWN''))',
        'live_equity_order_operator_resolution|live_equity_order_operator_resolution_operator_reference_check|CHECK (length(btrim(operator_reference)) > 0)',
        'live_equity_order_operator_resolution|live_equity_order_operator_resolution_evidence_reference_check|CHECK (length(btrim(evidence_reference)) > 0)',
        'customer_live_equity_risk_policy|customer_live_equity_risk_policy_operator_reference_check|CHECK (length(btrim(operator_reference)) > 0)'
    ] LOOP
        parts := string_to_array(spec, '|');
        IF NOT EXISTS (SELECT 1 FROM pg_constraint
                        WHERE conname = parts[2] AND conrelid = parts[1]::regclass) THEN
            EXECUTE format('ALTER TABLE %I ADD CONSTRAINT %I %s', parts[1], parts[2], parts[3]);
        END IF;
    END LOOP;
END $$;

-- 5. Indexes from V141. The active-attestation index serves readiness lookups;
--    the resolution and risk-policy keys are enforced by their primary keys above.
CREATE INDEX IF NOT EXISTS ix_hosting_attestation_active
    ON live_equity_hosting_attestation(broker, expires_at)
    WHERE revoked_at IS NULL;
