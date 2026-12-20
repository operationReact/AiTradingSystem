-- Derived underlying-regime preparation, never an executable candidate or retained chain quote.
CREATE TABLE mind_option_preparation (
    underlying VARCHAR(120) PRIMARY KEY,
    regime VARCHAR(32) NOT NULL,
    bar_at TIMESTAMPTZ,
    prepared_at TIMESTAMPTZ NOT NULL,
    hypotheses BIGINT NOT NULL CHECK (hypotheses>=0),
    state VARCHAR(32) NOT NULL CHECK (state IN ('WATCHLIST_ONLY','NO_REGIME_MATCH','DAILY_BARS_UNAVAILABLE'))
);
