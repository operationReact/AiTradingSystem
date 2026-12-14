-- Private, immutable exploratory model evidence derived from completed replay results.
CREATE TABLE mind_statistical_learning_receipt (
    run_id UUID NOT NULL REFERENCES mind_history_ingestion_run(id),
    model_key VARCHAR(64) NOT NULL CHECK (model_key='REGIME_PROBABILITY_V1'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    receipt_json JSONB NOT NULL,
    receipt_sha256 VARCHAR(64) NOT NULL CHECK (receipt_sha256 ~ '^[a-f0-9]{64}$'),
    PRIMARY KEY (run_id,model_key),
    CHECK (receipt_json->>'status'='EXPLORATORY_RESEARCH_ONLY'),
    CHECK (receipt_json->'promotionAllowed'='false'::jsonb),
    CHECK (receipt_json->'capitalAuthority'='false'::jsonb),
    CHECK (receipt_sha256=encode(sha256(convert_to(receipt_json::text,'UTF8')),'hex'))
);
