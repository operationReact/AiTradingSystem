package in.aitradingsystem.backtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Owner-private dataset selection. Proves that the bound owner can evaluate their own broker history,
 * that other subjects' rows never influence a result, that incomplete coverage is rejected rather than
 * filled, and that owner rows are never copied into the shared market-candle store.
 */
@TestPropertySource(properties = "MINTTICK_ANGEL_ONE_OWNER_SUB=owner-it-subject")
class OwnerPrivateDatasetIT extends AbstractPostgresIT {
    private static final String KEY_HEADER = "X-API-Key";
    private static final String OWNER = "owner-it-subject";
    private static final String OTHER = "another-customer-subject";
    private static final String SESSION = "2026-11-02";
    private static final String NEXT_DAY = "2026-11-03";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired OwnerPrivateCandleDataset ownerDataset;
    @Autowired in.aitradingsystem.provider.upstox.OwnerPrivateDailyHistoryRepository dailyHistory;

    private long instrumentId;
    private UUID catalogue;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM paper_backtest_validation");
        jdbc.update("DELETE FROM paper_backtest_trade");
        jdbc.update("DELETE FROM paper_backtest_run");
        jdbc.update("DELETE FROM market_candle");
        jdbc.update("DELETE FROM owner_private_daily_history_window");
        jdbc.update("DELETE FROM owner_private_daily_acquisition_limit");
        jdbc.update("DELETE FROM owner_private_daily_candle");
        jdbc.update("DELETE FROM owner_private_intraday_candle");
        jdbc.update("UPDATE instrument_catalogue_state SET active_version = NULL, activated_at = NULL WHERE singleton_id = 1");
        jdbc.update("DELETE FROM instrument_master");
        jdbc.update("DELETE FROM instrument_import_run");

        catalogue = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO instrument_import_run (id, status, source_url, completed_at, catalogue_version)
            VALUES (?, 'SUCCEEDED', 'test-fixture', now(), ?)
            """, catalogue, catalogue);
        jdbc.update("""
            INSERT INTO instrument_master
                (exchange_segment, exchange, symbol_token, trading_symbol, instrument_name, instrument_type,
                 expiry, strike, lot_size, tick_size, active, catalogue_version)
            VALUES ('NSE_EQ', 'NSE', 'owner-token', 'OWNER-EQ', 'Owner Equity', 'EQ',
                    NULL, NULL, 1, 0.05, TRUE, ?)
            """, catalogue);
        instrumentId = jdbc.queryForObject(
            "SELECT instrument_id FROM instrument_master WHERE trading_symbol = 'OWNER-EQ'", Long.class);
        jdbc.update("UPDATE instrument_catalogue_state SET active_version = ?, activated_at = now() WHERE singleton_id = 1",
            catalogue);
    }

    /** One complete 75-slot session for {@code subject}. Breakout sequence when {@code breakout}, else flat. */
    private void seedSession(String subject, String day, boolean breakout) {
        for (int m = 0; m < 75; m++) {
            String open = "100", high = "101", low = "99", close = "100";
            long volume = 100;
            if (breakout && m == 21) { open = "100"; high = "104"; low = "99.5"; close = "103"; volume = 300; }
            if (breakout && m == 22) { open = "103.5"; high = "106"; low = "103"; close = "105"; }
            if (breakout && m == 23) { open = "105"; high = "111"; low = "104"; close = "110.5"; }
            if (breakout && m >= 24) { open = "110.5"; high = "110.5"; low = "110.5"; close = "110.5"; }
            jdbc.update("""
                INSERT INTO owner_private_intraday_candle
                    (owner_subject, exchange, symbol_token, trading_symbol, interval, candle_time,
                     open_price, high_price, low_price, close_price, volume, source, fetched_at)
                VALUES (?, 'NSE', 'owner-token', 'OWNER-EQ', 'FIVE_MINUTE',
                        (? ::timestamp AT TIME ZONE 'Asia/Kolkata') + (? * interval '5 minutes'),
                        ?, ?, ?, ?, ?, 'ANGEL_ONE_OWNER_PRIVATE', now())
                """, subject, day + " 09:15:00", m,
                new BigDecimal(open), new BigDecimal(high), new BigDecimal(low), new BigDecimal(close), volume);
        }
    }

    private String request(String dataset, String interval, String to) {
        return """
            {"instrumentId":%d,"interval":"%s","fromDate":"%s","toDate":"%s",
             "strategyCode":"VOLUME_BREAKOUT_V1","dataset":"%s"}
            """.formatted(instrumentId, interval, SESSION, to, dataset);
    }

    @Test
    void boundOwnerEvaluatesOwnBrokerHistoryWithProvenanceAndCoverage() throws Exception {
        seedSession(OWNER, SESSION, true);

        mvc.perform(post("/api/backtests").header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("OWNER_PRIVATE_BROKER", "FIVE_MINUTE", SESSION)))
            .andExpect(status().isOk());

        var run = jdbc.queryForMap(
            "SELECT id, data_source, strategy_code, certification_status, coverage::text AS coverage, trade_count "
            + "FROM paper_backtest_run");
        assertThat(run.get("data_source")).isEqualTo("OWNER_PRIVATE_BROKER");
        assertThat(run.get("strategy_code")).isEqualTo("VOLUME_BREAKOUT_V1");
        assertThat(run.get("certification_status")).isEqualTo("PRELIMINARY_INSUFFICIENT_COVERAGE");
        assertThat(((Number) run.get("trade_count")).intValue()).isEqualTo(1);
        assertThat(run.get("coverage").toString()).contains("OWNER_PRIVATE_BROKER");

        // Owner rows are read in place and never copied into the shared store.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM market_candle", Integer.class)).isZero();

        mvc.perform(get("/api/backtests/" + run.get("id") + "/evidence").header(KEY_HEADER, API_KEY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataSource").value("OWNER_PRIVATE_BROKER"))
            .andExpect(jsonPath("$.strategyCode").value("VOLUME_BREAKOUT_V1"))
            .andExpect(jsonPath("$.certificationStatus").value("PRELIMINARY_INSUFFICIENT_COVERAGE"));
    }

    @Test
    void otherSubjectsRowsNeverInfluenceTheOwnerDataset() throws Exception {
        // The other subject's session would produce a trade if it were read; the owner's is flat, so the
        // correct result is zero trades. A trade here would mean another subject's rows were used.
        seedSession(OWNER, SESSION, false);
        seedSession(OTHER, SESSION, true);

        mvc.perform(post("/api/backtests").header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("OWNER_PRIVATE_BROKER", "FIVE_MINUTE", SESSION)))
            .andExpect(status().isOk());

        assertThat(jdbc.queryForObject("SELECT trade_count FROM paper_backtest_run", Integer.class)).isZero();
    }

    @Test
    void anotherSubjectsOnlyHistoryIsRejectedAsIncompleteForTheOwner() throws Exception {
        seedSession(OTHER, SESSION, true);

        mvc.perform(post("/api/backtests").header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("OWNER_PRIVATE_BROKER", "FIVE_MINUTE", SESSION)))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("DATA_COVERAGE_INCOMPLETE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_backtest_run", Integer.class)).isZero();
    }

    @Test
    void incompleteWindowIsRejectedWithExplicitCoverageAndNothingIsSynthesized() throws Exception {
        seedSession(OWNER, SESSION, true);
        // NEXT_DAY has no owner rows: the window is incomplete and must be refused, not filled.
        mvc.perform(post("/api/backtests").header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("OWNER_PRIVATE_BROKER", "FIVE_MINUTE", NEXT_DAY)))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("DATA_COVERAGE_INCOMPLETE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM owner_private_intraday_candle WHERE candle_time >= ? ",
            Integer.class, java.sql.Timestamp.valueOf("2026-11-02 00:00:00"))).isGreaterThan(0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_backtest_run", Integer.class)).isZero();
    }

    @Test
    void missingOwnerDailyCandlesAreNotSubstitutedFromIntraday() throws Exception {
        seedSession(OWNER, SESSION, true);
        var instrument = jdbc.queryForObject("""
            SELECT instrument_id,exchange_segment,exchange,symbol_token,trading_symbol,instrument_name,
                   instrument_type,expiry,strike,lot_size,tick_size,catalogue_version
              FROM instrument_master WHERE instrument_id=?
            """, (rs, row) -> new in.aitradingsystem.instrument.Instrument(
                rs.getLong("instrument_id"), rs.getString("exchange_segment"), rs.getString("exchange"),
                rs.getString("symbol_token"), rs.getString("trading_symbol"), rs.getString("instrument_name"),
                rs.getString("instrument_type"), rs.getObject("expiry", LocalDate.class),
                rs.getBigDecimal("strike"), rs.getInt("lot_size"), rs.getBigDecimal("tick_size"),
                rs.getObject("catalogue_version", UUID.class)), instrumentId);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ownerDataset.load(instrument,
                in.aitradingsystem.marketdata.HistoricalCandleInterval.ONE_DAY,
                LocalDate.parse(SESSION), LocalDate.parse(SESSION)))
            .isInstanceOf(BacktestException.class)
            .satisfies(failure -> assertThat(((BacktestException) failure).code())
                .isEqualTo("DATA_COVERAGE_INCOMPLETE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_backtest_run", Integer.class)).isZero();
    }

    @Test
    void upstoxDailyRowsAreReadableOnlyFromTheBoundOwnerDataset() throws Exception {
        LocalDate day = LocalDate.parse(SESSION);
        Instant attempted = Instant.now();
        Instant fetched = attempted.plusSeconds(1);
        assertThat(dailyHistory.claim(OWNER, "INE002A01018", day, day, attempted)).isTrue();
        var instrument = new in.aitradingsystem.instrument.Instrument(instrumentId, "NSE_CM", "NSE",
                "owner-token", "OWNER-EQ", "Owner Equity", "EQ", null, null, 1,
                new BigDecimal("0.05"), catalogue);
        dailyHistory.finish(OWNER, instrument, "INE002A01018", day, day, attempted, fetched,
                java.util.List.of(new in.aitradingsystem.provider.upstox.OwnerPrivateDailyHistoryRepository.DailyBar(
                    day, Instant.parse("2026-11-02T03:45:00Z"), new BigDecimal("100"),
                    new BigDecimal("105"), new BigDecimal("99"), new BigDecimal("104"), 1000)), 1, true);

        var loaded = ownerDataset.load(instrument,
                in.aitradingsystem.marketdata.HistoricalCandleInterval.ONE_DAY,
                day, day);

        assertThat(loaded.candles()).hasSize(1);
        assertThat(loaded.candles().getFirst().source()).isEqualTo("UPSTOX_OWNER_PRIVATE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM market_candle", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM owner_private_daily_candle WHERE owner_subject=? AND source='UPSTOX_OWNER_PRIVATE'
            """, Integer.class, OWNER)).isEqualTo(1);
    }

    @Test
    void ownerPrivateDailyArchiveAcceptsLegitimateWindowsLargerThanOneThousandSessions() {
        LocalDate from = LocalDate.of(2010, 1, 1);
        LocalDate through = from.plusDays(1099);
        Instant attempted = Instant.now();
        Instant fetched = attempted.plusSeconds(1);
        assertThat(dailyHistory.claim(OWNER, "INE002A01018", from, through, attempted)).isTrue();
        var instrument = new in.aitradingsystem.instrument.Instrument(instrumentId, "NSE_CM", "NSE",
                "owner-token", "OWNER-EQ", "Owner Equity", "EQ", null, null, 1,
                new BigDecimal("0.05"), catalogue);
        var bars = java.util.stream.IntStream.rangeClosed(0, 1099).mapToObj(offset -> {
            LocalDate session = from.plusDays(offset);
            Instant candleTime = session.atTime(9, 15).atZone(java.time.ZoneId.of("Asia/Kolkata")).toInstant();
            return new in.aitradingsystem.provider.upstox.OwnerPrivateDailyHistoryRepository.DailyBar(
                    session, candleTime, new BigDecimal("100"), new BigDecimal("105"),
                    new BigDecimal("99"), new BigDecimal("104"), 1000);
        }).toList();

        dailyHistory.finish(OWNER, instrument, "INE002A01018", from, through,
                attempted, fetched, bars, 1100, true);

        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM owner_private_daily_candle
             WHERE owner_subject=? AND isin=? AND session_date BETWEEN ? AND ?
            """, Integer.class, OWNER, "INE002A01018", from, through)).isEqualTo(1100);
        assertThat(jdbc.queryForObject("""
            SELECT received_sessions FROM owner_private_daily_history_window
             WHERE owner_subject=? AND isin=? AND date_from=? AND date_through=?
            """, Integer.class, OWNER, "INE002A01018", from, through)).isEqualTo(1100);
    }

    @Test
    void ownerDatasetRequiresTheOperatorCredential() throws Exception {
        seedSession(OWNER, SESSION, true);
        mvc.perform(post("/api/backtests")
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("OWNER_PRIVATE_BROKER", "FIVE_MINUTE", SESSION)))
            .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_backtest_run", Integer.class)).isZero();
    }

    @Test
    void unknownDatasetIsRejectedExplicitly() throws Exception {
        seedSession(OWNER, SESSION, true);
        mvc.perform(post("/api/backtests").header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("ANY_CUSTOMER_TABLE", "FIVE_MINUTE", SESSION)))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("INVALID_DATASET"));
    }

    @Test
    void marketDatasetStillRunsTheSharedStorePathWithoutOwnerRows() throws Exception {
        // Backward compatibility: an absent dataset keeps the shared path. With no shared candles the
        // request fails on the shared store's own history check, not on owner access.
        mvc.perform(post("/api/backtests").header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"instrumentId":%d,"interval":"FIVE_MINUTE","fromDate":"%s","toDate":"%s",
                     "strategyCode":"VOLUME_BREAKOUT_V1"}
                    """.formatted(instrumentId, SESSION, SESSION)))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("INSUFFICIENT_HISTORY"));
    }

    @Test
    void evidenceForAnUnknownRunIsNotFound() throws Exception {
        mvc.perform(get("/api/backtests/" + UUID.randomUUID() + "/evidence").header(KEY_HEADER, API_KEY))
            .andExpect(status().isNotFound());
    }
}
