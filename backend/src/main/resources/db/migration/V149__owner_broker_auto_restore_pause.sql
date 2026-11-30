-- Explicit owner disconnect survives process restarts; no credential or token data.
CREATE TABLE owner_broker_auto_restore_pause (
    user_id UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    broker VARCHAR(16) NOT NULL CHECK (broker IN ('ANGEL_ONE','UPSTOX')),
    paused_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, broker)
);
