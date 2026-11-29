package in.aitradingsystem.marketdata;

import java.time.LocalDate;
import java.time.LocalTime;

/**
 * Conservative common continuous cash-market window, not an instrument-specific
 * CAS eligibility classifier. NSE/CMTR/74466 introduced the earlier CTS end
 * for eligible cash securities on 2026-08-03. NSE/CMTR/77355 moves CAS to
 * 15:30 from 2026-12-07. Until dated security-master evidence is available,
 * do not allow intraday execution into the ambiguous closing auction period.
 */
public final class CashContinuousSessionPolicy {
    private CashContinuousSessionPolicy() {}
    public static final LocalDate CAS_START=LocalDate.of(2026,8,3);
    public static final LocalDate CAS_REVISION=LocalDate.of(2026,12,7);
    public static final LocalTime COMMON_CAS_CLOSE=LocalTime.of(15,15);

    public static boolean earlierAuctionRegime(LocalDate day) {
        return day!=null && !day.isBefore(CAS_START) && day.isBefore(CAS_REVISION);
    }

    public static LocalTime commonClose(MarketSession session) {
        var close=session.close().toLocalTime();
        return earlierAuctionRegime(session.tradeDate()) && close.isAfter(COMMON_CAS_CLOSE)
            ? COMMON_CAS_CLOSE : close;
    }
}
