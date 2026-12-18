-- Option baskets on any listed underlying (NIFTY, other indices, stocks).
-- Existing rows remain NIFTY, cash-settled. Settlement receipts are keyed by underlying and expiry.
ALTER TABLE mind_option_paper_basket
    ADD COLUMN underlying_key VARCHAR(96) NOT NULL DEFAULT 'NSE_INDEX|Nifty 50',
    ADD COLUMN underlying_symbol VARCHAR(40) NOT NULL DEFAULT 'NIFTY',
    ADD COLUMN settlement_kind VARCHAR(16) NOT NULL DEFAULT 'CASH' CHECK (settlement_kind IN ('CASH','PHYSICAL'));

ALTER TABLE mind_option_nifty_settlement
    ADD COLUMN underlying_key VARCHAR(96) NOT NULL DEFAULT 'NSE_INDEX|Nifty 50',
    ADD COLUMN underlying_symbol VARCHAR(40) NOT NULL DEFAULT 'NIFTY';

ALTER TABLE mind_option_paper_basket DROP CONSTRAINT mind_option_paper_basket_settlement_expiry_fkey;
ALTER TABLE mind_option_paper_basket_leg DROP CONSTRAINT mind_option_paper_basket_leg_settlement_expiry_fkey;
ALTER TABLE mind_option_nifty_settlement DROP CONSTRAINT mind_option_nifty_settlement_pkey;
ALTER TABLE mind_option_nifty_settlement ADD PRIMARY KEY (underlying_key, expiry);
ALTER TABLE mind_option_paper_basket ADD CONSTRAINT fk_mind_option_basket_settlement
    FOREIGN KEY (underlying_key, settlement_expiry) REFERENCES mind_option_nifty_settlement(underlying_key, expiry);
-- A physically settled (stock) option basket is never booked from a cash settlement price.
ALTER TABLE mind_option_paper_basket ADD CONSTRAINT ck_mind_option_basket_physical_not_cash_settled
    CHECK (settlement_kind = 'CASH' OR settlement_expiry IS NULL);

DROP INDEX ix_mind_option_basket_one_open_per_strategy;
CREATE UNIQUE INDEX ix_mind_option_basket_one_open_per_underlying_strategy
    ON mind_option_paper_basket(room_id, underlying_key, strategy_id) WHERE closed_at IS NULL;
ALTER TABLE mind_option_paper_basket DROP CONSTRAINT mind_option_paper_basket_room_id_strategy_id_signal_at_key;
ALTER TABLE mind_option_paper_basket ADD CONSTRAINT uq_mind_option_basket_signal
    UNIQUE (room_id, underlying_key, strategy_id, signal_at);
