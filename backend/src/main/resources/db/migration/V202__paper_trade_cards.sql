-- Trade cards: the evidence behind every PAPER decision, recorded when it happens.
-- signal_reasons: the strategy's own reason codes; signal_context: indicator values at the signal candle.
ALTER TABLE mind_live_research_signal ADD COLUMN signal_reasons jsonb;
ALTER TABLE mind_live_research_signal ADD COLUMN signal_context jsonb;
-- entry_context: checks passed, sizing and market backdrop at entry. exit_context: what happened.
ALTER TABLE mind_live_paper_trade ADD COLUMN entry_context jsonb;
ALTER TABLE mind_live_paper_trade ADD COLUMN exit_context jsonb;
-- Signals Mind saw but did not trade, with the reason, once per room and signal.
CREATE TABLE mind_paper_decision (
    room_id uuid NOT NULL,
    user_id uuid NOT NULL,
    signal_id uuid NOT NULL,
    engine varchar(32) NOT NULL,
    symbol varchar(64),
    strategy_id varchar(80),
    decided_at timestamptz NOT NULL,
    outcome varchar(80) NOT NULL,
    detail jsonb,
    PRIMARY KEY (room_id, signal_id)
);
CREATE INDEX ix_mind_paper_decision_recent ON mind_paper_decision(user_id, decided_at DESC);

-- Auto-traded PAPER positions for the Equity Swing, Equity Positional and Multibagger rooms.
CREATE TABLE mind_room_paper_trade (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL,
    room_id uuid NOT NULL REFERENCES customer_trading_room(id),
    engine varchar(32) NOT NULL CHECK (engine IN ('EQUITY_SWING','EQUITY_POSITIONAL','MULTIBAGGER')),
    instrument_id bigint NOT NULL,
    symbol varchar(64) NOT NULL,
    strategy_id varchar(80) NOT NULL,
    source_ref varchar(120) NOT NULL,
    quantity integer NOT NULL CHECK (quantity > 0),
    entry_order_id uuid NOT NULL,
    entry_at timestamptz NOT NULL,
    entry_price numeric NOT NULL,
    stop_price numeric,
    target_price numeric,
    planned_risk_paise bigint CHECK (planned_risk_paise IS NULL OR planned_risk_paise > 0),
    max_hold_days integer NOT NULL DEFAULT 0,
    signal_at timestamptz,
    entry_context jsonb,
    exit_order_id uuid,
    exit_at timestamptz,
    exit_reason varchar(40),
    exit_context jsonb,
    UNIQUE (room_id, source_ref)
);
CREATE UNIQUE INDEX ux_mind_room_paper_trade_open ON mind_room_paper_trade(room_id, instrument_id) WHERE exit_order_id IS NULL;
CREATE INDEX ix_mind_room_paper_trade_entry ON mind_room_paper_trade(room_id, entry_at DESC);
