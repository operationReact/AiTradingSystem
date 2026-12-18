CREATE TABLE mind_swing_paper_trade (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    room_id UUID NOT NULL REFERENCES customer_trading_room(id),
    room_kind VARCHAR(32) NOT NULL CHECK (room_kind IN ('EQUITY_SWING','EQUITY_POSITIONAL','EQUITY_MULTIBAGGER')),
    candidate_id BIGINT NOT NULL REFERENCES research_scan_candidate(id),
    instrument_id BIGINT NOT NULL,
    signal_candle_at TIMESTAMPTZ NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    stop_price NUMERIC(19,4) NOT NULL,
    target_price NUMERIC(19,4) NOT NULL,
    entry_order_id UUID NOT NULL,
    entry_at TIMESTAMPTZ NOT NULL,
    exit_due_at TIMESTAMPTZ NOT NULL,
    exit_order_id UUID,
    exit_at TIMESTAMPTZ,
    UNIQUE (room_id, candidate_id)
);
CREATE UNIQUE INDEX mind_swing_paper_one_instrument_per_daily_bar
    ON mind_swing_paper_trade(room_id, instrument_id, signal_candle_at);
CREATE UNIQUE INDEX mind_swing_paper_one_open_instrument
    ON mind_swing_paper_trade(room_id, instrument_id) WHERE exit_order_id IS NULL;
