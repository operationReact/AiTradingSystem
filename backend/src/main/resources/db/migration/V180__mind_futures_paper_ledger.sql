-- Isolated virtual futures custody. No broker order reference or LIVE room is permitted.
CREATE TABLE mind_futures_paper_position (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_user(id),
    room_id UUID NOT NULL REFERENCES customer_trading_room(id),
    instrument_key VARCHAR(96) NOT NULL,
    signal_session DATE NOT NULL,
    expiry DATE NOT NULL,
    lot_size INTEGER NOT NULL CHECK (lot_size > 0),
    entry_price NUMERIC(19,4) NOT NULL CHECK (entry_price > 0),
    margin_paise BIGINT NOT NULL CHECK (margin_paise > 0),
    entry_fee_paise BIGINT NOT NULL CHECK (entry_fee_paise >= 0),
    stop_price NUMERIC(19,4) NOT NULL,
    target_price NUMERIC(19,4) NOT NULL,
    entry_exchange_at TIMESTAMPTZ NOT NULL,
    entry_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    exit_price NUMERIC(19,4),
    exit_exchange_at TIMESTAMPTZ,
    exit_at TIMESTAMPTZ,
    exit_fee_paise BIGINT,
    realized_pnl_paise BIGINT,
    CHECK (target_price > entry_price AND stop_price < entry_price),
    CHECK ((exit_at IS NULL AND exit_price IS NULL AND exit_exchange_at IS NULL)
        OR (exit_at IS NOT NULL AND exit_price IS NOT NULL AND exit_exchange_at IS NOT NULL)),
    UNIQUE (room_id,signal_session)
);
CREATE UNIQUE INDEX mind_futures_paper_one_open_room
    ON mind_futures_paper_position(room_id) WHERE exit_at IS NULL;
CREATE INDEX mind_futures_paper_owner_room
    ON mind_futures_paper_position(user_id,room_id,entry_at DESC);
