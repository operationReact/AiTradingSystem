-- Real-data virtual option baskets; atomic all-leg fills and separate immutable receipts.
CREATE TABLE mind_option_paper_basket (
    id UUID PRIMARY KEY,
    room_id UUID NOT NULL REFERENCES customer_paper_account(room_id),
    user_id UUID NOT NULL REFERENCES app_user(id),
    strategy_id VARCHAR(30) NOT NULL,
    signal_at TIMESTAMPTZ NOT NULL,
    expiry DATE NOT NULL,
    locked_paise BIGINT NOT NULL CHECK (locked_paise > 0),
    entry_flow_paise BIGINT NOT NULL,
    entry_fees_paise BIGINT NOT NULL CHECK (entry_fees_paise > 0),
    created_at TIMESTAMPTZ NOT NULL,
    closed_at TIMESTAMPTZ,
    exit_flow_paise BIGINT,
    exit_fees_paise BIGINT,
    realized_pnl_paise BIGINT,
    UNIQUE(room_id,strategy_id,signal_at),
    CHECK ((closed_at IS NULL AND exit_flow_paise IS NULL AND exit_fees_paise IS NULL AND realized_pnl_paise IS NULL)
        OR (closed_at IS NOT NULL AND exit_flow_paise IS NOT NULL AND exit_fees_paise > 0 AND realized_pnl_paise IS NOT NULL))
);
CREATE UNIQUE INDEX ix_mind_option_basket_one_open ON mind_option_paper_basket(room_id) WHERE closed_at IS NULL;
CREATE TABLE mind_option_paper_basket_leg (
    basket_id UUID NOT NULL REFERENCES mind_option_paper_basket(id),
    instrument_key VARCHAR(72) NOT NULL,
    option_type VARCHAR(2) NOT NULL CHECK(option_type IN ('CE','PE')),
    strike NUMERIC(18,4) NOT NULL CHECK(strike > 0),
    signed_quantity INTEGER NOT NULL CHECK(signed_quantity <> 0 AND abs(signed_quantity) <= 20000),
    entry_price NUMERIC(18,4) NOT NULL CHECK(entry_price > 0),
    entry_exchange_at TIMESTAMPTZ NOT NULL,
    entry_observed_at TIMESTAMPTZ NOT NULL,
    exit_price NUMERIC(18,4) CHECK(exit_price > 0),
    exit_exchange_at TIMESTAMPTZ,
    exit_observed_at TIMESTAMPTZ,
    PRIMARY KEY(basket_id,instrument_key)
);
