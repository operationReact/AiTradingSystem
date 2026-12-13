-- Account preference only. No execution permission or credential is stored.
CREATE TABLE mind_owner_broker_preference (
    owner_id UUID PRIMARY KEY REFERENCES app_user(id) ON DELETE CASCADE,
    default_broker VARCHAR(12) NOT NULL CHECK (default_broker IN ('FLATTRADE','ANGEL_ONE','UPSTOX','NONE')),
    flattrade_enabled BOOLEAN NOT NULL,
    angel_one_enabled BOOLEAN NOT NULL,
    upstox_enabled BOOLEAN NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CHECK (default_broker = 'NONE'
        OR (default_broker = 'FLATTRADE' AND flattrade_enabled)
        OR (default_broker = 'ANGEL_ONE' AND angel_one_enabled)
        OR (default_broker = 'UPSTOX' AND upstox_enabled))
);
