-- Owner-private historical intake checkpoints; never expose or copy these rows to shared data.
CREATE TABLE owner_private_intraday_history_window (
    owner_subject VARCHAR(200) NOT NULL,
    exchange VARCHAR(8) NOT NULL CHECK (exchange = 'NSE'),
    symbol_token VARCHAR(32) NOT NULL,
    interval VARCHAR(20) NOT NULL CHECK (interval IN ('FIVE_MINUTE', 'ONE_HOUR')),
    date_from DATE NOT NULL,
    date_through DATE NOT NULL,
    attempted_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('RUNNING','SUCCEEDED','INCOMPLETE','FAILED')),
    expected_slots INT NOT NULL DEFAULT 0 CHECK (expected_slots >= 0),
    present_slots INT NOT NULL DEFAULT 0 CHECK (present_slots >= 0),
    error_code VARCHAR(80),
    PRIMARY KEY (owner_subject,exchange,symbol_token,interval,date_from,date_through),
    CHECK (date_through >= date_from AND date_through - date_from <= 13)
);
