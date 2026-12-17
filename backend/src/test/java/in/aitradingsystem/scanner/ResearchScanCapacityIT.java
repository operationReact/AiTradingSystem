package in.aitradingsystem.scanner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.instrument.Instrument;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

class ResearchScanCapacityIT extends AbstractPostgresIT {
    @Autowired JdbcClient jdbc;
    @Autowired ResearchScanRepository scans;

    private UUID runId;
    private Long candleInstrument;

    @AfterEach
    void cleanup() {
        if (runId != null) {
            jdbc.sql("DELETE FROM research_scan_run WHERE id=:id")
                .param("id", runId).update();
        }
        if (candleInstrument != null) {
            jdbc.sql("DELETE FROM market_candle WHERE instrument_id=:id")
                .param("id", candleInstrument).update();
        }
    }

    @Test
    void scheduledDailyPreflightAcceptsOnlyTheExpectedMidnightSession() {
        candleInstrument = 9_000_000_000L + Math.floorMod(UUID.randomUUID().getLeastSignificantBits(), 1_000_000_000L);
        String token = UUID.randomUUID().toString().substring(0, 20);
        var stock = new Instrument(candleInstrument, "NSE_CM", "NSE", token, "TEST-EQ", "Test", "EQ",
            null, null, 1, new BigDecimal("0.05"), UUID.randomUUID());
        for (String midnight : List.of("2026-10-28T18:30:00Z", "2026-10-29T18:30:00Z")) {
            jdbc.sql("""
                INSERT INTO market_candle(instrument_id,exchange,trading_symbol,symbol_token,interval,
                    candle_time,open_price,high_price,low_price,close_price,volume)
                VALUES(:id,'NSE','TEST-EQ',:token,'ONE_DAY',:at,100,102,99,101,100)
                """).param("id", candleInstrument).param("token", token)
                .param("at", java.sql.Timestamp.from(Instant.parse(midnight))).update();
        }
        Instant checkedAt = Instant.now().plusSeconds(5);
        assertThat(scans.scheduledReadyStocks(List.of(stock), "ONE_DAY", 2,
            Instant.parse("2026-10-30T03:45:00Z"), checkedAt)).containsExactly(stock);
        assertThat(scans.scheduledReadyStocks(List.of(stock), "ONE_DAY", 2,
            Instant.parse("2026-10-29T03:45:00Z"), checkedAt)).isEmpty();
        assertThat(scans.scheduledReadyStocks(List.of(stock), "FIVE_MINUTE", 2,
            Instant.parse("2026-10-30T03:45:00Z"), checkedAt)).isEmpty();
    }

    @Test
    void recordsFullScheduledCohortAndStrategySetButRejectsUnboundedRequest() {
        runId = UUID.randomUUID();
        String strategySet = "SWING_V1,".repeat(100);
        scans.createRun(runId, "ONE_DAY", 1500, strategySet);

        var persisted = jdbc.sql("SELECT requested_limit,strategy_set FROM research_scan_run WHERE id=:id")
            .param("id", runId)
            .query((rs, row) -> new Object[] {rs.getInt(1), rs.getString(2)}).single();
        assertThat(persisted[0]).isEqualTo(1500);
        assertThat(persisted[1]).isEqualTo(strategySet);

        assertThatThrownBy(() -> scans.createRun(UUID.randomUUID(), "ONE_DAY", 10001, strategySet))
            .isInstanceOf(DataIntegrityViolationException.class);
    }
}
