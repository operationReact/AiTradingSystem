-- Owner-attested (2026-12-17): full Trendlyne data rights for personal,
-- non-commercial research. Enables the existing verified enrichment worker.
INSERT INTO golden_data_provider(provider_id,provider_code,legal_name,source_kind)
VALUES ('6f1d6b52-6c1e-4b8a-9a52-7a3f0c1e7d01','TRENDLYNE','Trendlyne','EXTERNAL')
ON CONFLICT (provider_code) DO NOTHING;

INSERT INTO golden_source_rights_receipt(
    receipt_id,provider_id,source_domain,permitted_use,receipt_status,terms_digest,
    valid_from,verified_at,verified_by,source_reference,captured_at)
SELECT gen_random_uuid(),p.provider_id,'stock_parameters',u.use,'VERIFIED',
    '90e37d23a5977e419129483e98a72bdef1f6402e2e5fdf80c6a3f3e0aa5c1d15',
    TIMESTAMPTZ '2026-12-17 00:00:00+00',TIMESTAMPTZ '2026-12-17 15:00:00+00',
    'OWNER_ATTESTATION','owner-attested-full-rights-noncommercial-2026-12-17',
    TIMESTAMPTZ '2026-12-17 15:00:00+00'
FROM golden_data_provider p
CROSS JOIN (VALUES ('RAW_RETENTION'),('MODEL_TRAINING'),('MODEL_INFERENCE'),('END_USER_DISPLAY')) u(use)
WHERE p.provider_code='TRENDLYNE'
  AND NOT EXISTS (SELECT 1 FROM golden_source_rights_receipt r
      WHERE r.provider_id=p.provider_id AND r.source_domain='stock_parameters'
        AND r.permitted_use=u.use AND r.receipt_status='VERIFIED' AND r.revoked_at IS NULL);
