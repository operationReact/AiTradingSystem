-- Dedicated automated PAPER contract evidence and reconciliation. No seeded grants.
CREATE TABLE mind_live_paper_contract (
    strategy_id VARCHAR(80) NOT NULL REFERENCES intraday_strategy_eligibility(strategy_id),
    evaluator_revision VARCHAR(40) NOT NULL CHECK (evaluator_revision ~ '^[a-f0-9]{40}$'),
    provider VARCHAR(16) NOT NULL CHECK (provider IN ('UPSTOX','ANGEL_ONE','FLATTRADE')),
    execution_contract VARCHAR(40) NOT NULL CHECK (execution_contract = 'MIND_LONG_PAPER_V1'),
    evidence_ref TEXT NOT NULL CHECK (length(trim(evidence_ref)) > 0),
    approved_by VARCHAR(120) NOT NULL CHECK (length(trim(approved_by)) > 0),
    approved_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at > approved_at),
    revoked_at TIMESTAMPTZ,
    PRIMARY KEY(strategy_id,evaluator_revision,provider,execution_contract)
);
CREATE TABLE mind_live_paper_trade (
    user_id UUID NOT NULL REFERENCES app_user(id),
    room_id UUID NOT NULL REFERENCES customer_trading_room(id),
    signal_id UUID NOT NULL REFERENCES mind_live_research_signal(signal_id),
    instrument_id BIGINT NOT NULL CHECK (instrument_id>0),
    quantity INTEGER NOT NULL CHECK (quantity BETWEEN 1 AND 10000),
    stop_price NUMERIC NOT NULL CHECK (stop_price>0),
    target_price NUMERIC NOT NULL CHECK (target_price>stop_price),
    entry_order_id UUID NOT NULL UNIQUE REFERENCES customer_paper_manual_order(id),
    entry_at TIMESTAMPTZ NOT NULL,
    exit_order_id UUID UNIQUE REFERENCES customer_paper_manual_order(id),
    exit_reason VARCHAR(24) CHECK (exit_reason IN ('STOP_LOSS','TARGET','SESSION_EXIT')),
    exit_at TIMESTAMPTZ,
    PRIMARY KEY(user_id,room_id,signal_id),
    CHECK ((exit_order_id IS NULL AND exit_reason IS NULL AND exit_at IS NULL)
        OR (exit_order_id IS NOT NULL AND exit_reason IS NOT NULL AND exit_at IS NOT NULL AND exit_at>=entry_at))
);
CREATE UNIQUE INDEX mind_live_paper_one_open_instrument
    ON mind_live_paper_trade(room_id,instrument_id) WHERE exit_order_id IS NULL;
CREATE INDEX mind_live_paper_room_history ON mind_live_paper_trade(user_id,room_id,entry_at DESC);
