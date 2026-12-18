package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;

/** Conservative spread screen for automated long-option PAPER entries only. */
final class FnoPaperOptionEntrySpread {
    private static final BigDecimal BPS = BigDecimal.valueOf(10_000);
    private static final BigDecimal MAX_SPREAD_BPS = BigDecimal.valueOf(500);

    private FnoPaperOptionEntrySpread() {}

    static boolean acceptable(BigDecimal bid, BigDecimal ask) {
        return bid != null && ask != null && bid.signum() > 0
            && ask.signum() > 0 && ask.compareTo(bid) >= 0
            && ask.subtract(bid).multiply(BPS)
                .compareTo(ask.multiply(MAX_SPREAD_BPS)) <= 0;
    }
}
