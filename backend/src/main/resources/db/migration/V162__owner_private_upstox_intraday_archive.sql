-- Dedicated owner-private Upstox cash-equity research archive.
-- Never promote to market_candle or shared Mind model features.
CREATE TABLE owner_private_upstox_intraday_candle (
    owner_subject VARCHAR(200) NOT NULL,
    isin VARCHAR(12) NOT NULL CHECK (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
    trading_symbol VARCHAR(100) NOT NULL,
    session_date DATE NOT NULL,
    candle_time TIMESTAMPTZ NOT NULL,
    open_price NUMERIC(20,6) NOT NULL CHECK (open_price > 0),
    high_price NUMERIC(20,6) NOT NULL CHECK (high_price > 0),
    low_price NUMERIC(20,6) NOT NULL CHECK (low_price > 0),
    close_price NUMERIC(20,6) NOT NULL CHECK (close_price > 0),
    volume BIGINT NOT NULL CHECK (volume > 0),
    source VARCHAR(48) NOT NULL CHECK (source = 'UPSTOX_OWNER_PRIVATE'),
    fetched_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY(owner_subject,isin,candle_time),
    CHECK (high_price >= GREATEST(low_price,open_price,close_price)
       AND low_price <= LEAST(open_price,close_price)),
    CHECK ((candle_time AT TIME ZONE 'Asia/Kolkata')::date = session_date)
);
CREATE INDEX owner_private_upstox_intraday_session
    ON owner_private_upstox_intraday_candle(owner_subject,isin,session_date);
CREATE TABLE owner_private_upstox_intraday_attempt (
    owner_subject VARCHAR(200) NOT NULL,
    isin VARCHAR(12) NOT NULL,
    session_date DATE NOT NULL,
    attempted_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('RUNNING','SUCCEEDED','FAILED')),
    PRIMARY KEY(owner_subject,isin,session_date)
);

-- Private aggregate preliminary research output, never certification or shared model training.
CREATE TABLE owner_private_upstox_intraday_research (
    owner_subject VARCHAR(200) NOT NULL,
    isin VARCHAR(12) NOT NULL,
    date_from DATE NOT NULL,
    date_through DATE NOT NULL,
    policy_version VARCHAR(40) NOT NULL,
    attempted_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    status VARCHAR(24) NOT NULL CHECK (status IN ('RUNNING','COMPLETE_UNCERTIFIED','FAILED')),
    evaluation_count INTEGER NOT NULL DEFAULT 0 CHECK (evaluation_count >= 0),
    strategy_count INTEGER NOT NULL DEFAULT 0 CHECK (strategy_count >= 0),
    result_json JSONB,
    PRIMARY KEY(owner_subject,isin,date_from,date_through,policy_version)
);
