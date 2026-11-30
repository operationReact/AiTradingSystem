package in.aitradingsystem.marketdata;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.support.AbstractPostgresIT;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Validates the coverage SQL (present-per-IST-session grouping, retry state, failures) against a real
 * PostgreSQL schema, with the instrument master mocked so the test owns a fixed token. Expected slots
 * come from the real exchange calendar, so the assertions hold regardless of the seeded holiday set.
 */
class IntradayCoverageIT extends AbstractPostgresIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired MarketSessionCalendar calendar;

    private static final String TOKEN = "2885";

    private LocalDate firstTradingDay(LocalDate start) {
        for (LocalDate d = start; d.isBefore(start.plusDays(20)); d = d.plusDays(1)) {
            if (calendar.isTradingDay(d) && !calendar.expectedSlots(d, HistoricalCandleInterval.FIVE_MINUTE).isEmpty()) {
                return d;
            }
        }
        throw new IllegalStateException("No trading day found for coverage IT");
    }

    @Test void coverageReflectsActualPresentCountsPerSessionAndInterval() {
        String owner = "coverage-it-" + UUID.randomUUID();
        var instruments = mock(InstrumentMasterService.class);
        when(instruments.activeInstrumentBySymbol("NSE", "RELIANCE-EQ")).thenReturn(Optional.of(new Instrument(
                7L, "NSE_CM", "NSE", TOKEN, "RELIANCE-EQ", "Reliance", "EQ", null, null, 1,
                new BigDecimal("0.05"), UUID.randomUUID())));
        when(instruments.activeInstrumentBySymbol("NSE", "FAKE-EQ")).thenReturn(Optional.empty());
        var service = new IntradayCoverageService(jdbc, calendar, instruments, "RELIANCE-EQ,FAKE-EQ");

        LocalDate day = firstTradingDay(LocalDate.of(2026, 11, 16));
        var fiveSlots = calendar.expectedSlots(day, HistoricalCandleInterval.FIVE_MINUTE);
        var hourSlots = calendar.expectedSlots(day, HistoricalCandleInterval.ONE_HOUR);
        assertTrue(fiveSlots.size() >= 2 && !hourSlots.isEmpty());

        try {
            // FIVE_MINUTE: insert all but the last expected slot -> partial, missing exactly one.
            for (int i = 0; i < fiveSlots.size() - 1; i++) {
                insert(owner, "FIVE_MINUTE", fiveSlots.get(i).timestamp());
            }
            // ONE_HOUR: insert every expected slot -> complete and eligible.
            for (var slot : hourSlots) insert(owner, "ONE_HOUR", slot.timestamp());
            jdbc.update("""
                INSERT INTO owner_private_intraday_cursor
                  (owner_subject,exchange,symbol_token,interval,attempted_at,status,received_rows)
                VALUES (?,'NSE',?,'FIVE_MINUTE',?, 'SUCCEEDED', ?)
                """, owner, TOKEN, OffsetDateTime.now(ZoneOffset.UTC), fiveSlots.size() - 1);
            jdbc.update("""
                INSERT INTO owner_private_intraday_history_window
                  (owner_subject,exchange,symbol_token,interval,date_from,date_through,attempted_at,
                   status,expected_slots,present_slots,error_code)
                VALUES (?,'NSE',?,'FIVE_MINUTE',?,?,?, 'INCOMPLETE', ?, ?, 'HTTP_429')
                """, owner, TOKEN, day, day, OffsetDateTime.now(ZoneOffset.UTC),
                fiveSlots.size(), fiveSlots.size() - 1);

            var report = service.ownerCoverage(owner, day, day, Instant.parse("2026-11-30T12:00:00Z"));

            assertEquals(2, report.targetInstrumentCount());
            assertEquals(1, report.resolvedInstrumentCount());
            assertEquals(List.of("FAKE-EQ"), report.unresolvedSymbols());
            assertEquals(64, report.eligibleSnapshotId().length());

            var reliance = report.instruments().stream()
                    .filter(i -> "RELIANCE-EQ".equals(i.symbol())).findFirst().orElseThrow();
            assertEquals("RESOLVED", reliance.resolution());
            var five = reliance.intervals().stream()
                    .filter(iv -> iv.interval().equals("FIVE_MINUTE")).findFirst().orElseThrow();
            assertEquals(1, five.requestedSessions());
            assertEquals(0, five.completeSessions());
            assertEquals(1, five.missingTotal());
            assertEquals(fiveSlots.size() - 1, five.presentTotal());
            var hour = reliance.intervals().stream()
                    .filter(iv -> iv.interval().equals("ONE_HOUR")).findFirst().orElseThrow();
            assertEquals(1, hour.completeSessions());
            assertEquals(1, hour.eligibleSessions());
            assertEquals("SUCCEEDED", reliance.retryStateByInterval().get("FIVE_MINUTE"));
            assertFalse(reliance.recentFailures().isEmpty());
            assertEquals("HTTP_429", reliance.recentFailures().getFirst().errorCode());
            assertNotNull(reliance.lastCandleTime());

            // Partial instrument (5m short) -> partiallyCovered, not fully, not missing.
            assertEquals(0, report.fullyCoveredInstruments());
            assertEquals(1, report.partiallyCoveredInstruments());
            assertEquals(0, report.missingInstruments());

            // An off-grid substitute and a zero-volume closing bar must not turn a partial
            // session into an eligible one, even though its raw row count exceeds expected.
            insert(owner, "FIVE_MINUTE", fiveSlots.getLast().timestamp().plusSeconds(60));
            insert(owner, "FIVE_MINUTE", fiveSlots.getLast().timestamp());
            jdbc.update("UPDATE owner_private_intraday_candle SET volume=0 WHERE owner_subject=? AND interval='FIVE_MINUTE' AND candle_time=?",
                    owner, OffsetDateTime.ofInstant(fiveSlots.getLast().timestamp(), ZoneOffset.UTC));
            var checked = service.ownerCoverage(owner, day, day, Instant.parse("2026-11-30T12:00:00Z"))
                    .instruments().stream().filter(i -> "RELIANCE-EQ".equals(i.symbol())).findFirst().orElseThrow()
                    .intervals().stream().filter(i -> "FIVE_MINUTE".equals(i.interval())).findFirst().orElseThrow()
                    .sessions().getFirst();
            assertEquals(fiveSlots.size() - 1, checked.present());
            assertEquals(1, checked.missing());
            assertEquals(1, checked.offCalendar());
            assertEquals(1, checked.zeroVolume());
            assertTrue(checked.anomalous());
            assertFalse(checked.eligible());
        } finally {
            jdbc.update("DELETE FROM owner_private_intraday_candle WHERE owner_subject=?", owner);
            jdbc.update("DELETE FROM owner_private_intraday_cursor WHERE owner_subject=?", owner);
            jdbc.update("DELETE FROM owner_private_intraday_history_window WHERE owner_subject=?", owner);
        }
    }

    private void insert(String owner, String interval, Instant at) {
        jdbc.update("""
            INSERT INTO owner_private_intraday_candle
              (owner_subject,exchange,symbol_token,trading_symbol,interval,candle_time,
               open_price,high_price,low_price,close_price,volume,source,fetched_at)
            VALUES (?,'NSE',?,?,?,?,?,?,?,?,?,'ANGEL_ONE_OWNER_PRIVATE',?)
            """, owner, TOKEN, "RELIANCE-EQ", interval,
            OffsetDateTime.ofInstant(at, ZoneOffset.UTC),
            BigDecimal.valueOf(100), BigDecimal.valueOf(110), BigDecimal.valueOf(90),
            BigDecimal.valueOf(105), 1000L, OffsetDateTime.ofInstant(at, ZoneOffset.UTC));
    }
}
