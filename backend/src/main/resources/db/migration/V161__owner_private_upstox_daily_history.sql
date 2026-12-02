-- Owner-private Upstox daily research history. Never join or copy these rows
-- into shared market_candle, the Golden Source, or another owner's dataset.
CREATE TABLE owner_private_daily_candle (
    owner_subject VARCHAR(200) NOT NULL,
    exchange VARCHAR(8) NOT NULL CHECK (exchange = 'NSE'),
    instrument_id BIGINT NOT NULL CHECK (instrument_id > 0),
    trading_symbol VARCHAR(100) NOT NULL,
    symbol_token VARCHAR(32) NOT NULL,
    catalogue_version UUID NOT NULL,
    isin VARCHAR(12) NOT NULL CHECK (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
    upstox_instrument_key VARCHAR(40) NOT NULL,
    interval VARCHAR(20) NOT NULL CHECK (interval = 'ONE_DAY'),
    session_date DATE NOT NULL,
    candle_time TIMESTAMPTZ NOT NULL,
    open_price NUMERIC(20,6) NOT NULL CHECK (open_price > 0),
    high_price NUMERIC(20,6) NOT NULL CHECK (high_price > 0),
    low_price NUMERIC(20,6) NOT NULL CHECK (low_price > 0),
    close_price NUMERIC(20,6) NOT NULL CHECK (close_price > 0),
    volume BIGINT NOT NULL CHECK (volume >= 0),
    source VARCHAR(48) NOT NULL CHECK (source = 'UPSTOX_OWNER_PRIVATE'),
    fetched_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (owner_subject, exchange, isin, session_date),
    CONSTRAINT ck_owner_private_daily_ohlc CHECK (
      high_price >= low_price AND high_price >= open_price AND high_price >= close_price
      AND low_price <= open_price AND low_price <= close_price
    ),
    CONSTRAINT ck_owner_private_daily_key CHECK (
      upstox_instrument_key = 'NSE_EQ|' || isin
    )
);
CREATE INDEX ix_owner_private_daily_lookup
  ON owner_private_daily_candle(owner_subject, instrument_id, interval, session_date DESC);

CREATE TABLE owner_private_daily_history_window (
    owner_subject VARCHAR(200) NOT NULL,
    exchange VARCHAR(8) NOT NULL CHECK (exchange = 'NSE'),
    isin VARCHAR(12) NOT NULL CHECK (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
    date_from DATE NOT NULL,
    date_through DATE NOT NULL,
    attempted_at TIMESTAMPTZ NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 1 CHECK (attempt_count BETWEEN 1 AND 10),
    completed_at TIMESTAMPTZ,
    status VARCHAR(16) NOT NULL CHECK (status IN ('RUNNING','SUCCEEDED','INCOMPLETE','FAILED')),
    expected_sessions INTEGER CHECK (expected_sessions >= 0),
    received_sessions INTEGER CHECK (received_sessions >= 0),
    error_code VARCHAR(80),
    PRIMARY KEY (owner_subject, exchange, isin, date_from, date_through),
    CHECK (date_from <= date_through),
    CHECK (received_sessions IS NULL OR expected_sessions IS NULL OR received_sessions <= expected_sessions)
);
CREATE INDEX ix_owner_private_daily_window_retry
  ON owner_private_daily_history_window(owner_subject, exchange, isin, attempted_at)
  WHERE status IN ('RUNNING','INCOMPLETE','FAILED');

-- Cross-request owner rate gate so multiple app workers share one conservative quota.
CREATE TABLE owner_private_daily_acquisition_limit (
    owner_subject VARCHAR(200) PRIMARY KEY,
    last_started_at TIMESTAMPTZ NOT NULL
);
