-- Owner-private one-minute option prices for replaying strategies on real quotes.
-- Upstox allows storage for the account holder's own private use only: never expose these rows to
-- other users or any customer API. Prices are INR paise per underlying unit.
CREATE TABLE mind_option_price_contract (
    id INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    instrument_key VARCHAR(80) NOT NULL,
    underlying_key VARCHAR(96) NOT NULL,
    expiry DATE NOT NULL,
    option_type CHAR(2) NOT NULL CHECK (option_type IN ('CE','PE')),
    strike_paise INTEGER NOT NULL CHECK (strike_paise > 0),
    lot_size INTEGER NOT NULL CHECK (lot_size > 0),
    -- Exchange tokens are reused after expiry, so the key alone does not identify a contract.
    UNIQUE (instrument_key, underlying_key, expiry, option_type, strike_paise, lot_size)
);
CREATE TABLE mind_option_price_minute (
    minute_at TIMESTAMPTZ NOT NULL,
    contract_id INTEGER NOT NULL REFERENCES mind_option_price_contract(id),
    quoted_at TIMESTAMPTZ NOT NULL,
    ltp_paise INTEGER NOT NULL CHECK (ltp_paise > 0),
    bid_paise INTEGER CHECK (bid_paise > 0),
    ask_paise INTEGER CHECK (ask_paise > 0),
    bid_quantity INTEGER,
    ask_quantity INTEGER,
    volume BIGINT,
    open_interest BIGINT,
    iv REAL,
    delta REAL,
    PRIMARY KEY (minute_at, contract_id),
    CHECK ((bid_paise IS NULL) = (ask_paise IS NULL)),
    CHECK (bid_paise IS NULL OR bid_paise <= ask_paise)
);
