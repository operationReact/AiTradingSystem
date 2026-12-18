-- Trendlyne slower-moving research evidence (scores, fundamentals, daily technicals,
-- broker consensus). Research context only: never a trading price or order trigger.
CREATE TABLE trendlyne_stock_metric (
    stock_code     VARCHAR(64)  NOT NULL,
    metric         VARCHAR(64)  NOT NULL,
    value          NUMERIC(24,6) NOT NULL,
    provider_as_of DATE         NOT NULL,
    acquired_at    TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (stock_code, metric),
    CHECK (stock_code ~ '^[A-Za-z0-9_.&-]{1,64}$'),
    CHECK (metric ~ '^[a-z0-9_]{1,64}$')
);
CREATE INDEX ix_trendlyne_stock_metric_acquired ON trendlyne_stock_metric(acquired_at);

CREATE TABLE trendlyne_stock_broker (
    stock_code          VARCHAR(64) PRIMARY KEY CHECK (stock_code ~ '^[A-Za-z0-9_.&-]{1,64}$'),
    avg_target          NUMERIC(24,6),
    avg_upside_percent  NUMERIC(24,6),
    agg_rating          NUMERIC(24,6),
    brokers_covering    INTEGER,
    buy_1y              INTEGER,
    hold_1y             INTEGER,
    sell_1y             INTEGER,
    provider_updated_at TIMESTAMPTZ,
    buy_sell_zone       VARCHAR(64),
    acquired_at         TIMESTAMPTZ NOT NULL
);

-- Codes Trendlyne explicitly could not resolve (error 1012); skipped until retried.
CREATE TABLE trendlyne_unresolved_code (
    stock_code  VARCHAR(64) PRIMARY KEY CHECK (stock_code ~ '^[A-Za-z0-9_.&-]{1,64}$'),
    observed_at TIMESTAMPTZ NOT NULL
);

-- Effect of Trendlyne evidence recorded on each automatic intraday PAPER entry.
ALTER TABLE mind_live_paper_trade
    ADD COLUMN trendlyne_effect  VARCHAR(24),
    ADD COLUMN trendlyne_reasons VARCHAR(500),
    ADD COLUMN trendlyne_as_of   DATE;
