package in.aitradingsystem.mind;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MindEquityRoomTraderTest {
    private static BigDecimal b(String v) { return new BigDecimal(v); }

    private MindEquityRoomTrader trader() {
        var calendar = mock(MarketSessionCalendar.class);
        when(calendar.isTradingDay(any(LocalDate.class))).thenAnswer(a -> {
            var d = (LocalDate) a.getArgument(0);
            return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;
        });
        return new MindEquityRoomTrader(null, null, null, null, calendar, Clock.systemUTC(), 10);
    }

    private static MindEquityRoomTrader.OpenTrade trade(String engine, String stop, String target, String enteredAt, int hold) {
        return new MindEquityRoomTrader.OpenTrade(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), engine, 1, "X-EQ", 10,
            b("100"), stop == null ? null : b(stop), target == null ? null : b(target), Instant.parse(enteredAt), hold,
            "MULTIBAGGER".equals(engine) ? "X" : null);
    }

    @Test void swingExitsOnStopTargetOrAfterFifteenTradingDays() {
        var t = trader();
        var swing = trade("EQUITY_SWING", "93", "114", "2026-12-21T04:00:00Z", 15);
        var now = Instant.parse("2026-12-22T05:00:00Z");
        assertEquals("STOP_LOSS", t.exitReason(swing, b("92.95"), now, null));
        assertEquals("TARGET", t.exitReason(swing, b("114"), now, null));
        assertNull(t.exitReason(swing, b("100"), now, null));
        // 21 Dec 2026 (Mon) + 15 trading days = 11 Jan 2027.
        assertNull(t.exitReason(swing, b("100"), Instant.parse("2027-01-08T05:00:00Z"), null));
        assertEquals("TIME_EXIT", t.exitReason(swing, b("100"), Instant.parse("2027-01-11T05:00:00Z"), null));
    }

    @Test void multibaggerExitsOnlyOnDeepDrawdownOrFailedThesis() {
        var t = trader();
        var mb = trade("MULTIBAGGER", null, null, "2026-12-21T04:00:00Z", 0);
        var now = Instant.parse("2027-06-01T05:00:00Z");
        assertNull(t.exitReason(mb, b("70"), now, TrendlyneResearchVerdict.Effect.SUPPORTS));
        assertEquals("DRAWDOWN_LIMIT", t.exitReason(mb, b("65"), now, null));
        assertEquals("THESIS_FAILED", t.exitReason(mb, b("120"), now, TrendlyneResearchVerdict.Effect.CAUTION));
    }

    @Test void helpersParseRecordedText() {
        assertEquals(List.of("RSI14_CROSS_ABOVE_50", "CLOSE_ABOVE_50_DAY_SMA"),
            MindEquityRoomTrader.reasons("RSI14_CROSS_ABOVE_50|CLOSE_ABOVE_50_DAY_SMA|"));
        assertEquals("AEROFLEX", MindEquityRoomTrader.stockCode("MB:2026-12-21:AEROFLEX"));
        assertNull(MindEquityRoomTrader.stockCode("SCAN:2026-12-18:42"));
        assertEquals(15, MindEquityRoomTrader.maxHoldDays("EQUITY_SWING"));
        assertEquals(60, MindEquityRoomTrader.maxHoldDays("EQUITY_POSITIONAL"));
        assertEquals(0, MindEquityRoomTrader.maxHoldDays("MULTIBAGGER"));
        assertEquals(0, b("142.55").compareTo(MindEquityRoomTrader.aligned(b("142.57"), b("0.05"))));
        assertEquals(LocalDate.of(2026, 12, 18), trader().previousTradingDay(LocalDate.of(2026, 12, 21)));
        assertTrue(MindEquityRoomTrader.POSITIONAL_STRATEGIES.contains("SWING_52W_HIGH_BREAKOUT_V1"));
        assertFalse(MindEquityRoomTrader.POSITIONAL_STRATEGIES.contains("SWING_RSI2_MEANREV_V1"));
    }
}
