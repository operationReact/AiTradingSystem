package in.aitradingsystem.mind;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class PaperSizingPolicyTest {
    private static BigDecimal b(String v) { return new BigDecimal(v); }

    @Test void fixedRiskGivesSameLossWhateverTheStock() {
        // Calm: ₹1,000 with 1% stop -> 50 shares (₹50,000, at the intraday cap).
        var calm = PaperSizingPolicy.equity("EQUITY_INTRADAY", b("1000"), b("990"), b("0"));
        assertEquals(50, calm.quantity());
        assertEquals(50_000, calm.plannedRiskPaise());
        assertEquals(5_000_000, calm.investPaise());
        // Jumpy: ₹100 with 5% stop -> 100 shares (₹10,000) for the same ₹500 risk.
        var jumpy = PaperSizingPolicy.equity("EQUITY_INTRADAY", b("100"), b("95"), b("0"));
        assertEquals(100, jumpy.quantity());
        assertEquals(50_000, jumpy.plannedRiskPaise());
    }

    @Test void investmentCapNeverRoundsUp() {
        // 0.1% stop would allow 500 shares (₹1,00,000); the ₹50,000 cap allows 50.
        var capped = PaperSizingPolicy.equity("EQUITY_INTRADAY", b("1000"), b("999"), b("0"));
        assertEquals(50, capped.quantity());
        assertTrue(capped.plannedRiskPaise() < 50_000);
        assertEquals("PRICE_ABOVE_MAX_INVESTMENT",
            PaperSizingPolicy.equity("EQUITY_INTRADAY", b("60000"), b("59990"), b("0")).skipReason());
    }

    @Test void swingAndPositionalSkipStopsWiderThanTheRoomAllows() {
        assertEquals("STOP_TOO_WIDE", PaperSizingPolicy.equity("EQUITY_SWING", b("100"), b("91"), b("0")).skipReason());
        var swing = PaperSizingPolicy.equity("EQUITY_SWING", b("100"), b("93"), b("0"));
        assertEquals(142, swing.quantity()); // ₹1,000 / ₹7
        assertNull(PaperSizingPolicy.equity("EQUITY_POSITIONAL", b("100"), b("89"), b("0")).skipReason());
        assertEquals("STOP_TOO_WIDE", PaperSizingPolicy.equity("EQUITY_POSITIONAL", b("100"), b("87"), b("0")).skipReason());
    }

    @Test void multibaggerIsFixedInvestment() {
        var mb = PaperSizingPolicy.equity("MULTIBAGGER", b("240"), null, b("0"));
        assertEquals(104, mb.quantity()); // ₹25,000 / ₹240
        assertEquals("PRICE_ABOVE_FIXED_INVESTMENT", PaperSizingPolicy.equity("MULTIBAGGER", b("30000"), null, b("0")).skipReason());
    }

    @Test void futuresTakeWholeLotsWithinRiskOnly() {
        // ₹2,000 risk; 20-point stop x lot 75 = ₹1,500 per lot -> 1 lot.
        var one = PaperSizingPolicy.futuresLots("FUTURES_INTRADAY", b("25000"), b("24980"), 75, true);
        assertEquals(1, one.quantity());
        assertEquals(150_000, one.plannedRiskPaise());
        // 40-point stop = ₹3,000 per lot -> skip rather than round up.
        assertEquals("ONE_LOT_RISK_ABOVE_LIMIT",
            PaperSizingPolicy.futuresLots("FUTURES_INTRADAY", b("25000"), b("24960"), 75, true).skipReason());
        // Positional allows ₹4,000 and at most 2 lots.
        assertEquals(2, PaperSizingPolicy.futuresLots("FUTURES_POSITIONAL", b("100"), b("101"), 1000, false).quantity());
    }

    @Test void optionBasketsAreOneLotWithinMaxLoss() {
        assertEquals(1, PaperSizingPolicy.optionBasket("OPTIONS_INTRADAY", 499_999).quantity());
        assertEquals("BASKET_MAX_LOSS_ABOVE_LIMIT", PaperSizingPolicy.optionBasket("OPTIONS_INTRADAY", 500_001).skipReason());
        assertEquals(1, PaperSizingPolicy.optionBasket("OPTIONS_POSITIONAL", 1_500_000).quantity());
        // Nifty call of about Rs 11,000: Rs 2,750 stop plus Rs 100 cost.
        assertEquals(285_000, PaperSizingPolicy.boughtOption("OPTIONS_INTRADAY", 1_100_000, 2500, 10_000).plannedRiskPaise());
        assertEquals("PREMIUM_ABOVE_LIMIT", PaperSizingPolicy.boughtOption("OPTIONS_INTRADAY", 2_000_001, 2500, 0).skipReason());
        assertEquals("PLANNED_STOP_LOSS_ABOVE_LIMIT", PaperSizingPolicy.boughtOption("OPTIONS_INTRADAY", 2_000_000, 2500, 1).skipReason());
        assertThrows(IllegalArgumentException.class, () -> PaperSizingPolicy.rule("UNKNOWN"));
    }
}
