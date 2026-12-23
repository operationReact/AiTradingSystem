-- One owner's virtual daily plan: a fresh fixed PAPER amount each session, used only on same-day trades
-- that Mind's equity and options forward tests have just opened. No wallet and no broker orders.
CREATE TABLE mind_daily_plan_trade (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    session_date DATE NOT NULL,
    source VARCHAR(8) NOT NULL CHECK (source IN ('EQUITY','OPTION')),
    source_id UUID NOT NULL,
    symbol VARCHAR(64) NOT NULL,
    strategy_id VARCHAR(64) NOT NULL,
    direction VARCHAR(8) NOT NULL CHECK (direction IN ('LONG','SHORT')),
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    entry_at TIMESTAMPTZ NOT NULL,
    value_paise BIGINT NOT NULL CHECK (value_paise > 0),
    planned_loss_paise BIGINT NOT NULL CHECK (planned_loss_paise > 0),
    exit_at TIMESTAMPTZ,
    charges_paise BIGINT,
    net_pnl_paise BIGINT,
    UNIQUE (owner_id, source, source_id),
    CHECK ((exit_at IS NULL) = (net_pnl_paise IS NULL) AND (exit_at IS NULL) = (charges_paise IS NULL))
);
CREATE INDEX mind_daily_plan_trade_day ON mind_daily_plan_trade(owner_id, session_date);
