package in.aitradingsystem.backtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * End-to-end: a scanner strategy runs through the production PaperBacktestService, persists its
 * run, trades and certification evidence in PostgreSQL (V145 applied), and unsupported codes are
 * rejected explicitly. Runs in the Testcontainers CI job.
 */
class StrategyBacktestPersistenceIT extends AbstractPostgresIT {
    private static final String KEY_HEADER = "X-API-Key";
    private static final String SESSION_DATE = "2026-11-02";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    private long instrumentId;
    private UUID catalogue;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM paper_backtest_validation");
        jdbc.update("DELETE FROM paper_backtest_trade");
        jdbc.update("DELETE FROM paper_backtest_run");
        jdbc.update("DELETE FROM market_candle");
        jdbc.update("DELETE FROM candle_backfill_checkpoint");
        jdbc.update("DELETE FROM candle_backfill_run");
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
            VALUES ('NSE_EQ', 'NSE', 'scanner-token', 'SCANNER-EQ', 'Scanner Equity', 'EQ',
                    NULL, NULL, 1, 0.05, TRUE, ?)
            """, catalogue);
        instrumentId = jdbc.queryForObject(
            "SELECT instrument_id FROM instrument_master WHERE trading_symbol = 'SCANNER-EQ'", Long.class);
        jdbc.update("UPDATE instrument_catalogue_state SET active_version = ?, activated_at = now() WHERE singleton_id = 1",
            catalogue);
    }

    /**
     * One complete NSE session of FIVE_MINUTE bars (09:15 to 15:25 start times, 75 slots). The quality gate
     * requires every expected slot to be present, so a partial session is correctly rejected. Bars 0-23 carry
     * the breakout sequence: a flat run, a breakout with 3x volume, an entry bar and a 2R target bar. The rest
     * of the session is flat.
     */
    private void seedBreakoutSession() {
        for (int m = 0; m < 21; m++) {
            insertBar(m, "100", "101", "99", "100", 100);
        }
        insertBar(21, "100", "104", "99.5", "103", 300);   // breakout signal candle
        insertBar(22, "103.5", "106", "103", "105", 100);  // entry at this open
        insertBar(23, "105", "111", "104", "110.5", 100);  // target 110 reached
        for (int m = 24; m < 75; m++) {
            insertBar(m, "110.5", "110.5", "110.5", "110.5", 100);
        }
    }

    private void insertBar(int index, String open, String high, String low, String close, long volume) {
        jdbc.update("""
            INSERT INTO market_candle
                (instrument_id, exchange, trading_symbol, symbol_token, catalogue_version, interval,
                 candle_time, open_price, high_price, low_price, close_price, volume, source, fetched_at)
            VALUES (?, 'NSE', 'SCANNER-EQ', 'scanner-token', ?, 'FIVE_MINUTE',
                    (? ::timestamp AT TIME ZONE 'Asia/Kolkata') + (? * interval '5 minutes'),
                    ?, ?, ?, ?, ?, 'ANGEL_ONE_SMARTAPI', now())
            """, instrumentId, catalogue, SESSION_DATE + " 09:15:00", index,
            new java.math.BigDecimal(open), new java.math.BigDecimal(high),
            new java.math.BigDecimal(low), new java.math.BigDecimal(close), volume);
    }

    private String request(String strategyCode) {
        return """
            {"instrumentId":%d,"interval":"FIVE_MINUTE","fromDate":"%s","toDate":"%s","strategyCode":"%s"}
            """.formatted(instrumentId, SESSION_DATE, SESSION_DATE, strategyCode);
    }

    @Test
    void scannerStrategyRunsThroughTheProductionServiceAndPersistsEvidence() throws Exception {
        seedBreakoutSession();

        var response = mvc.perform(post("/api/backtests")
                .header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("VOLUME_BREAKOUT_V1")))
            .andReturn().getResponse();
        // Report the response body on failure so the rejection reason is visible in CI logs.
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

        Integer runs = jdbc.queryForObject(
            "SELECT count(*) FROM paper_backtest_run WHERE strategy_code = 'VOLUME_BREAKOUT_V1'", Integer.class);
        assertThat(runs).isEqualTo(1);

        var run = jdbc.queryForMap("""
            SELECT strategy_code, evaluation_engine, square_off_time, data_source, certification_status,
                   certification_reasons::text AS reasons, coverage::text AS coverage,
                   fast_period, slow_period, stop_buffer_percent, target_risk_reward, trade_count
              FROM paper_backtest_run WHERE strategy_code = 'VOLUME_BREAKOUT_V1'
            """);
        assertThat(run.get("evaluation_engine")).isEqualTo("STRATEGY_BACKTEST_ENGINE");
        assertThat(run.get("square_off_time")).isEqualTo("15:15");
        assertThat(run.get("data_source")).isEqualTo("MARKET_CANDLE");
        // One session is far below the certification minimum, so the run is preliminary only.
        assertThat(run.get("certification_status")).isEqualTo("PRELIMINARY_INSUFFICIENT_COVERAGE");
        assertThat(run.get("reasons").toString()).contains("COVERAGE_BELOW_MINIMUM_SESSIONS",
            "OUT_OF_SAMPLE_NOT_EVALUATED", "WALK_FORWARD_NOT_EVALUATED");
        // jsonb::text adds spaces after separators, so compare parsed fields rather than raw text.
        var coverage = new com.fasterxml.jackson.databind.ObjectMapper().readTree(run.get("coverage").toString());
        assertThat(coverage.get("sessions").asInt()).isEqualTo(1);
        assertThat(coverage.get("candles").asInt()).isEqualTo(75);
        assertThat(run.get("fast_period")).isNull();
        assertThat(run.get("slow_period")).isNull();
        assertThat(run.get("stop_buffer_percent")).isNull();
        assertThat(run.get("target_risk_reward")).isNull();
        assertThat(((Number) run.get("trade_count")).intValue()).isEqualTo(1);

        var trade = jdbc.queryForMap("""
            SELECT exit_reason, stop_loss, target_price, quantity
              FROM paper_backtest_trade t JOIN paper_backtest_run r ON r.id = t.run_id
             WHERE r.strategy_code = 'VOLUME_BREAKOUT_V1'
            """);
        assertThat(trade.get("exit_reason")).isEqualTo("TAKE_PROFIT");
        assertThat(((java.math.BigDecimal) trade.get("stop_loss")).compareTo(new java.math.BigDecimal("99.50")))
            .isZero();
    }

    @Test
    void unknownStrategyCodeIsRejectedExplicitly() throws Exception {
        seedBreakoutSession();
        mvc.perform(post("/api/backtests")
                .header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("NOT_A_REGISTERED_STRATEGY")))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("UNSUPPORTED_STRATEGY"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_backtest_run", Integer.class)).isZero();
    }

    @Test
    void unsupportedScannerIntervalIsRejectedBeforeReadingCandles() throws Exception {
        mvc.perform(post("/api/backtests")
                .header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("OPENING_RANGE_BREAKOUT_V1").replace("FIVE_MINUTE", "ONE_HOUR")))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("UNSUPPORTED_STRATEGY_INTERVAL"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_backtest_run", Integer.class)).isZero();
    }

    @Test
    void newsImpactIsNotForcedIntoThePriceOnlyPath() throws Exception {
        seedBreakoutSession();
        mvc.perform(post("/api/backtests")
                .header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("NEWS_IMPACT_V1")))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("NEWS_EVALUATOR_NOT_IMPLEMENTED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_backtest_run", Integer.class)).isZero();
    }

    @Test
    void malformedStrategyCodeIsRejectedBeforeAnyLookup() throws Exception {
        mvc.perform(post("/api/backtests")
                .header(KEY_HEADER, API_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request("volume breakout; DROP TABLE x")))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("INVALID_STRATEGY_CODE"));
    }
}
