package in.aitradingsystem.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import in.aitradingsystem.marketdata.IndianCashMarketCalendar;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaperEquityQuoteVerifierTest {
    private static final long ID = 77L;
    private static final Instant NOW = Instant.parse("2026-10-30T04:30:00Z"); // 10:00 IST
    private final MarketLastTickStore ticks = mock(MarketLastTickStore.class);
    private final IndianCashMarketCalendar calendar = mock(IndianCashMarketCalendar.class);
    private PaperEquityQuoteVerifier verifier;

    @BeforeEach
    void setUp() {
        verifier = new PaperEquityQuoteVerifier(ticks, calendar, true, 15, new BigDecimal("5"));
        when(calendar.isInsideCashSession(any(Instant.class))).thenReturn(true);
    }

    private void tick(BigDecimal ltp, Instant at) {
        when(ticks.lastFor(any())).thenReturn(Map.of(ID, new MarketLastTickStore.LastTick(ltp, null, at)));
    }

    @Test
    void verifiedServerQuoteSetsThePriceNotTheCaller() {
        tick(new BigDecimal("101.30"), NOW.minusSeconds(5));
        var quote = verifier.verify(ID, new BigDecimal("104.00"), NOW);
        assertThat(quote.price()).isEqualByComparingTo("101.30");
        assertThat(quote.exchangeAt()).isEqualTo(NOW.minusSeconds(5));
        assertThat(quote.source()).isEqualTo(PaperEquityQuoteVerifier.SOURCE);
    }

    @Test
    void missingQuoteIsRejected() {
        when(ticks.lastFor(any())).thenReturn(Map.of());
        assertReason(() -> verifier.verify(ID, null, NOW), "PAPER_QUOTE_MISSING");
    }

    @Test
    void quoteForAnotherInstrumentIsRejected() {
        when(ticks.lastFor(any())).thenReturn(Map.of(ID + 1,
                new MarketLastTickStore.LastTick(new BigDecimal("100"), null, NOW.minusSeconds(1))));
        assertReason(() -> verifier.verify(ID, null, NOW), "PAPER_QUOTE_MISMATCH");
    }

    @Test
    void invalidQuoteIsRejected() {
        tick(BigDecimal.ZERO, NOW.minusSeconds(1));
        assertReason(() -> verifier.verify(ID, null, NOW), "PAPER_QUOTE_INVALID");
        tick(new BigDecimal("100"), null);
        assertReason(() -> verifier.verify(ID, null, NOW), "PAPER_QUOTE_INVALID");
    }

    @Test
    void staleQuoteIsRejected() {
        tick(new BigDecimal("100"), NOW.minusSeconds(16));
        assertReason(() -> verifier.verify(ID, null, NOW), "PAPER_QUOTE_STALE");
    }

    @Test
    void futureQuoteIsRejected() {
        tick(new BigDecimal("100"), NOW.plusSeconds(3));
        assertReason(() -> verifier.verify(ID, null, NOW), "PAPER_QUOTE_FUTURE");
    }

    @Test
    void quoteTradedOutsideTheSessionIsRejected() {
        Instant overnight = NOW.minusSeconds(10);
        tick(new BigDecimal("100"), overnight);
        when(calendar.isInsideCashSession(overnight)).thenReturn(false);
        assertReason(() -> verifier.verify(ID, null, NOW), "PAPER_QUOTE_OUTSIDE_SESSION");
    }

    @Test
    void closedSessionIsRejectedBeforeAnyQuoteIsRead() {
        when(calendar.isInsideCashSession(NOW)).thenReturn(false);
        assertReason(() -> verifier.verify(ID, null, NOW), "PAPER_QUOTE_SESSION_CLOSED");
    }

    @Test
    void referenceFarFromServerQuoteIsRejected() {
        tick(new BigDecimal("100"), NOW.minusSeconds(1));
        assertReason(() -> verifier.verify(ID, new BigDecimal("105.01"), NOW), "PAPER_QUOTE_REFERENCE_MISMATCH");
        assertThat(verifier.verify(ID, new BigDecimal("105.00"), NOW).price()).isEqualByComparingTo("100");
    }

    @Test
    void invalidConfigurationIsRefused() {
        assertThatThrownBy(() -> new PaperEquityQuoteVerifier(ticks, calendar, true, 0, BigDecimal.ONE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaperEquityQuoteVerifier(ticks, calendar, true, 15, new BigDecimal("21")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertReason(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOf(ExecutionNotReadyException.class)
                .satisfies(e -> assertThat(((ExecutionNotReadyException) e).reasonCode()).isEqualTo(code));
    }
}
