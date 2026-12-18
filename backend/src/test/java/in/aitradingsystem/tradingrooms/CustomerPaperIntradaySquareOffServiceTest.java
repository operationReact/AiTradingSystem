package in.aitradingsystem.tradingrooms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CustomerPaperIntradaySquareOffServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-21T09:50:00Z"); // 15:20 IST
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CustomerPaperOrderService orders = mock(CustomerPaperOrderService.class);
    private final InstrumentMasterService instruments = mock(InstrumentMasterService.class);
    private final MarketLastTickStore ticks = mock(MarketLastTickStore.class);
    private final MarketSessionCalendar calendar = mock(MarketSessionCalendar.class);
    private final UUID owner = UUID.randomUUID(), room = UUID.randomUUID();
    private final CustomerPaperIntradaySquareOffService service = new CustomerPaperIntradaySquareOffService(
            jdbc, orders, instruments, ticks, calendar, Clock.systemUTC(), true);

    @SuppressWarnings("unchecked")
    private void positions(CustomerPaperIntradaySquareOffService.Position... p) {
        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of(p));
    }

    private void tick(long id, String ltp, Instant at) {
        when(ticks.lastFor(List.of(id))).thenReturn(Map.of(id,
                new MarketLastTickStore.LastTick(new BigDecimal(ltp), null, at)));
    }

    @Test void sellsOpenIntradayPositionAtTickAlignedQuote() {
        when(calendar.isInsideCashSession(NOW)).thenReturn(true);
        positions(new CustomerPaperIntradaySquareOffService.Position(owner, room, 417378, 1));
        tick(417378, "1380.83", NOW.minusSeconds(3));
        var instrument = mock(Instrument.class);
        when(instrument.tickSize()).thenReturn(new BigDecimal("0.05"));
        when(instruments.requireActiveInstrument(417378)).thenReturn(instrument);

        var result = service.squareOff(NOW);

        assertEquals(1, result.sold());
        verify(orders).submit(owner, room, "intraday-squareoff-2026-12-21-417378-1",
                417378, "SELL", 1, new BigDecimal("1380.8"));
    }

    @Test void skipsStaleQuoteWithoutOrdering() {
        when(calendar.isInsideCashSession(NOW)).thenReturn(true);
        positions(new CustomerPaperIntradaySquareOffService.Position(owner, room, 423501, 1));
        tick(423501, "1588.20", NOW.minusSeconds(60));

        assertEquals(1, service.squareOff(NOW).skipped());
        verify(orders, never()).submit(any(), any(), anyString(), anyLong(), anyString(), anyInt(), any());
    }

    @Test void doesNothingOutsideCashSession() {
        when(calendar.isInsideCashSession(NOW)).thenReturn(false);
        assertEquals(0, service.squareOff(NOW).sold());
        verify(orders, never()).submit(any(), any(), anyString(), anyLong(), anyString(), anyInt(), any());
    }

    @Test void sellLimitRoundsDownToTick() {
        assertEquals(new BigDecimal("48.75"),
                CustomerPaperIntradaySquareOffService.sellLimit(new BigDecimal("48.77"), new BigDecimal("0.05")));
        assertThrows(IllegalArgumentException.class,
                () -> CustomerPaperIntradaySquareOffService.sellLimit(new BigDecimal("10"), BigDecimal.ZERO));
        verify(orders, never()).submit(any(), eq(room), anyString(), anyLong(), anyString(), anyInt(), any());
    }
}
