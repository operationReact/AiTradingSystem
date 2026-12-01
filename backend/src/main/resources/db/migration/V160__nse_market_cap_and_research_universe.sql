-- Dated immutable report custody and a non-destructive shared classification view.
CREATE TABLE nse_market_cap_report (
    report_date date PRIMARY KEY,
    observed_at timestamptz NOT NULL,
    source_url text NOT NULL,
    payload_sha256 varchar(64) NOT NULL,
    csv_payload bytea NOT NULL,
    row_count integer NOT NULL CHECK (row_count BETWEEN 1000 AND 10000),
    CHECK (octet_length(csv_payload) BETWEEN 1 AND 8000000)
);
CREATE TABLE nse_market_cap_security (
    report_date date NOT NULL REFERENCES nse_market_cap_report(report_date),
    trading_symbol varchar(64) NOT NULL,
    series varchar(12) NOT NULL,
    security_name varchar(200) NOT NULL,
    category varchar(32) NOT NULL,
    last_trade_date date,
    market_cap_inr numeric NOT NULL,
    issue_size numeric,
    face_value_inr numeric,
    close_price_inr numeric,
    PRIMARY KEY (report_date,trading_symbol)
);
CREATE VIEW market_cap_latest AS
    SELECT s.* FROM nse_market_cap_security s
    WHERE s.report_date = (SELECT max(report_date) FROM nse_market_cap_report
        WHERE report_date <= (now() AT TIME ZONE 'Asia/Kolkata')::date
        AND observed_at <= now());
CREATE VIEW market_research_universe_member AS
    SELECT universe_code,trading_symbol,company_name,sector,source,as_of
      FROM market_universe_member
    UNION ALL
    SELECT 'NANOCAP'::varchar(32), c.trading_symbol, c.security_name,
        NULL::varchar(80), 'MINTTICK_CUSTOM_NANO_NSE_MCAP'::varchar(160), c.report_date
    FROM market_cap_latest c
    WHERE c.series='EQ' AND upper(c.category)='LISTED'
        AND c.market_cap_inr>0 AND c.market_cap_inr<5000000000
        AND c.report_date >= (now() AT TIME ZONE 'Asia/Kolkata')::date - 7
        AND c.last_trade_date >= c.report_date - 7
        AND upper(c.security_name) !~ '(ETF|MUTUAL FUND|REIT|INVIT|EXCHANGE TRADED FUND|INDEX FUND)'
        AND upper(c.trading_symbol) NOT LIKE 'DUMMY%'
        AND upper(c.trading_symbol) NOT LIKE '%NSETEST%'
        AND (SELECT count(DISTINCT universe_code) FROM market_universe_member
            WHERE universe_code IN ('NIFTY100','MIDCAP150','SMALLCAP250','MICROCAP250'))=4
        AND NOT EXISTS (SELECT 1 FROM market_universe_member m
            WHERE m.trading_symbol=c.trading_symbol AND m.universe_code IN
            ('NIFTY50','NIFTY100','NIFTY500','MIDCAP150','SMALLCAP250','MICROCAP250'))
        AND EXISTS (SELECT 1 FROM instrument_master i
            JOIN instrument_catalogue_state s ON s.singleton_id=1 AND s.active_version=i.catalogue_version
            WHERE i.active AND i.exchange='NSE' AND i.exchange_segment='NSE_CM'
              AND i.trading_symbol=c.trading_symbol
              AND (coalesce(i.instrument_type,'')='' OR upper(i.instrument_type)='EQ'));
