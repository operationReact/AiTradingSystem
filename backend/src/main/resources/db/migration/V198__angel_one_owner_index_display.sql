-- Private owner display only. Reviewed public SmartAPI guidance and owner authorization:
-- docs/architecture/minttick-angel-one-owner-index-display-20261220.md
-- No raw retention, training, inference, redistribution or order permissions.
INSERT INTO golden_data_provider(provider_id,provider_code,legal_name,source_kind)
VALUES ('cd35daab-26c7-40be-91d9-0ec9d36b0c81','ANGEL_ONE','Angel One','EXTERNAL')
ON CONFLICT (provider_code) DO NOTHING;

INSERT INTO golden_source_rights_receipt(
    receipt_id,provider_id,source_domain,permitted_use,receipt_status,terms_digest,
    valid_from,verified_at,verified_by,source_reference,captured_at)
SELECT gen_random_uuid(),p.provider_id,'historical_index_owner_display','END_USER_DISPLAY','VERIFIED',
    '79738e936a0a04c3fd109704e56f8d827d759fb6974200bf485adaa837e5aa18',now(),now(),'OWNER_AUTHORIZATION_PUBLIC_PROVIDER_GUIDANCE',
    'docs/architecture/minttick-angel-one-owner-index-display-20261220.md',now()
FROM golden_data_provider p
WHERE p.provider_code='ANGEL_ONE' AND p.source_kind='EXTERNAL'
  AND NOT EXISTS (SELECT 1 FROM golden_source_rights_receipt r
    WHERE r.provider_id=p.provider_id AND r.source_domain='historical_index_owner_display'
        AND r.permitted_use='END_USER_DISPLAY');
