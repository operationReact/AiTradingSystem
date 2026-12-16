-- Isolated one-share forward simulation; NEVER a customer wallet or broker order.
CREATE TABLE mind_equity_forward_paper (
    owner_id UUID NOT NULL REFERENCES app_user(id),
    signal_id UUID NOT NULL REFERENCES mind_live_research_signal(signal_id),
    instrument_id BIGINT NOT NULL CHECK(instrument_id>0),
    strategy_id VARCHAR(32) NOT NULL,
    direction VARCHAR(8) NOT NULL CHECK(direction IN ('LONG','SHORT')),
    provider VARCHAR(16) NOT NULL,
    catalogue_version UUID NOT NULL,
    evaluator_revision VARCHAR(64) NOT NULL,
    model_version VARCHAR(32) NOT NULL DEFAULT 'FORWARD_ONE_SHARE_V1'
        CHECK(model_version='FORWARD_ONE_SHARE_V1'),
    entry_at TIMESTAMPTZ NOT NULL,
    entry_tick_at TIMESTAMPTZ NOT NULL,
    entry_price NUMERIC NOT NULL CHECK(entry_price>0),
    entry_fee NUMERIC NOT NULL CHECK(entry_fee>=0),
    stop_price NUMERIC NOT NULL CHECK(stop_price>0),
    target_price NUMERIC NOT NULL CHECK(target_price>0),
    exit_at TIMESTAMPTZ,
    exit_tick_at TIMESTAMPTZ,
    exit_price NUMERIC CHECK(exit_price>0),
    exit_fee NUMERIC CHECK(exit_fee>=0),
    net_pnl NUMERIC,
    exit_reason VARCHAR(24) CHECK(exit_reason IN ('STOP','TARGET','SESSION_EXIT','RESTART_EXIT')),
    PRIMARY KEY(owner_id,signal_id),
    CHECK(entry_tick_at<=entry_at),
    CHECK((direction='LONG' AND stop_price<entry_price AND target_price>entry_price)
       OR (direction='SHORT' AND stop_price>entry_price AND target_price<entry_price)),
    CHECK((exit_at IS NULL AND exit_tick_at IS NULL AND exit_price IS NULL AND exit_fee IS NULL AND net_pnl IS NULL AND exit_reason IS NULL)
       OR (exit_at IS NOT NULL AND exit_tick_at IS NOT NULL AND exit_price IS NOT NULL AND exit_fee IS NOT NULL AND net_pnl IS NOT NULL AND exit_reason IS NOT NULL AND exit_tick_at>entry_tick_at AND exit_tick_at<=exit_at AND exit_at>=entry_at))
);
CREATE UNIQUE INDEX mind_equity_forward_open_rule_idx ON mind_equity_forward_paper(owner_id,strategy_id,instrument_id)
    WHERE exit_at IS NULL;
CREATE INDEX mind_equity_forward_open_owner_idx ON mind_equity_forward_paper(owner_id,entry_at)
    WHERE exit_at IS NULL;
