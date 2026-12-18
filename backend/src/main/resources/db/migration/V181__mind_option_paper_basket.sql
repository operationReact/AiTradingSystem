-- Real-data virtual option baskets; atomic all-leg fills and separate immutable receipts.
-- Operator-attested NIFTY cash settlement evidence from NSE Clearing.
CREATE TABLE mind_option_nifty_settlement (
    expiry DATE PRIMARY KEY,
    underlying_price NUMERIC(18,4) NOT NULL CHECK (underlying_price > 0),
    source_file VARCHAR(64) NOT NULL,
    source_sha256 CHAR(64) NOT NULL CHECK (source_sha256 ~ '^[0-9a-f]{64}$'),
    attested_by VARCHAR(200) NOT NULL,
    source_kind VARCHAR(24) NOT NULL DEFAULT 'OPERATOR_ATTESTED' CHECK(source_kind IN ('OPERATOR_ATTESTED','NSE_ARCHIVE_HTTPS')),
    recorded_at TIMESTAMPTZ NOT NULL
);
-- Losses beyond available virtual cash remain explicitly recorded as debt.
ALTER TABLE customer_paper_account ADD COLUMN option_debt_paise BIGINT NOT NULL DEFAULT 0 CHECK(option_debt_paise>=0);
ALTER TABLE customer_paper_account ADD CONSTRAINT ck_option_debt_halted CHECK(option_debt_paise=0 OR halted);
CREATE TABLE mind_option_paper_basket (
    id UUID PRIMARY KEY,
    room_id UUID NOT NULL REFERENCES customer_paper_account(room_id),
    user_id UUID NOT NULL REFERENCES app_user(id),
    strategy_id VARCHAR(30) NOT NULL,
    signal_at TIMESTAMPTZ NOT NULL,
    expiry DATE NOT NULL,
    locked_paise BIGINT NOT NULL CHECK (locked_paise > 0),
    margin_required_paise BIGINT CHECK(margin_required_paise>0),
    margin_observed_at TIMESTAMPTZ,
    margin_current_required_paise BIGINT CHECK(margin_current_required_paise>0),
    margin_checked_at TIMESTAMPTZ,
    entry_flow_paise BIGINT NOT NULL,
    entry_fees_paise BIGINT NOT NULL CHECK (entry_fees_paise > 0),
    created_at TIMESTAMPTZ NOT NULL,
    high_water_pnl_paise BIGINT CHECK(high_water_pnl_paise>=0),
    intelligence_version VARCHAR(40),
    selection_score INTEGER CHECK(selection_score BETWEEN 1 AND 100),
    CHECK ((intelligence_version IS NULL)=(selection_score IS NULL)),
    closed_at TIMESTAMPTZ,
    settlement_expiry DATE REFERENCES mind_option_nifty_settlement(expiry),
    exit_flow_paise BIGINT,
    exit_fees_paise BIGINT,
    realized_pnl_paise BIGINT,
    UNIQUE(room_id,strategy_id,signal_at),
    CHECK (settlement_expiry IS NULL OR (settlement_expiry=expiry AND closed_at IS NOT NULL)),
    CHECK ((margin_required_paise IS NULL)=(margin_observed_at IS NULL)),
    CHECK ((margin_current_required_paise IS NULL)=(margin_checked_at IS NULL)),
    CHECK (margin_current_required_paise IS NULL OR margin_required_paise IS NOT NULL),
    CHECK ((closed_at IS NULL AND exit_flow_paise IS NULL AND exit_fees_paise IS NULL AND realized_pnl_paise IS NULL)
        OR (closed_at IS NOT NULL AND exit_flow_paise IS NOT NULL AND exit_fees_paise >= 0 AND realized_pnl_paise IS NOT NULL))
);
CREATE UNIQUE INDEX ix_mind_option_basket_one_open_per_strategy ON mind_option_paper_basket(room_id,strategy_id) WHERE closed_at IS NULL;
CREATE TABLE mind_option_paper_basket_leg (
    basket_id UUID NOT NULL REFERENCES mind_option_paper_basket(id),
    instrument_key VARCHAR(72) NOT NULL,
    expiry DATE NOT NULL,
    settlement_expiry DATE REFERENCES mind_option_nifty_settlement(expiry),
    option_type VARCHAR(2) NOT NULL CHECK(option_type IN ('CE','PE')),
    strike NUMERIC(18,4) NOT NULL CHECK(strike > 0),
    signed_quantity INTEGER NOT NULL CHECK(signed_quantity <> 0 AND abs(signed_quantity) <= 20000),
    entry_price NUMERIC(18,4) NOT NULL CHECK(entry_price > 0),
    entry_exchange_at TIMESTAMPTZ NOT NULL,
    entry_observed_at TIMESTAMPTZ NOT NULL,
    exit_price NUMERIC(18,4) CHECK(exit_price >= 0),
    exit_exchange_at TIMESTAMPTZ,
    exit_observed_at TIMESTAMPTZ,
    CHECK ((exit_exchange_at IS NULL) = (exit_observed_at IS NULL)),
    CHECK (settlement_expiry IS NULL OR (settlement_expiry=expiry AND exit_price IS NOT NULL AND exit_exchange_at IS NULL)),
    PRIMARY KEY(basket_id,instrument_key)
);

CREATE INDEX ix_mind_option_basket_closed_rank ON mind_option_paper_basket(room_id,user_id,closed_at DESC,id) WHERE closed_at IS NOT NULL;
