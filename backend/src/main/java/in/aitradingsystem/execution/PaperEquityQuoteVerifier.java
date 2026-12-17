package in.aitradingsystem.execution;

import in.aitradingsystem.marketdata.IndianCashMarketCalendar;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Server-owned price for a PAPER cash-equity fill.
 *
 * <p>The fill price comes only from the latest exchange-timestamped live tick that the server's own
 * broker feed persisted for the order's canonical instrument. The caller's reference price never sets
 * the fill; it is only compared against the verified quote so that a wrong-instrument or far-off
 * request is rejected instead of filled. Missing, invalid, out-of-session, future-dated, stale or
 * mismatched quotes are rejected with an explicit reason code.
 */
@Component
public class PaperEquityQuoteVerifier {
    public static final String SOURCE = "MARKET_LAST_TICK";
    private static final Duration FUTURE_TOLERANCE = Duration.ofSeconds(2);

    private final MarketLastTickStore ticks;
    private final IndianCashMarketCalendar calendar;
    private final boolean required;
    private final long maxAgeSeconds;
    private final BigDecimal maxReferenceDeviationPercent;

    public PaperEquityQuoteVerifier(MarketLastTickStore ticks, IndianCashMarketCalendar calendar,
            @Value("${app.paper.equity.server-quote.required:true}") boolean required,
            @Value("${app.paper.equity.server-quote.max-age-seconds:15}") long maxAgeSeconds,
            @Value("${app.paper.equity.server-quote.max-reference-deviation-percent:5}")
            BigDecimal maxReferenceDeviationPercent) {
        if (maxAgeSeconds < 1 || maxAgeSeconds > 300) {
            throw new IllegalArgumentException("PAPER quote max age must be between 1 and 300 seconds");
        }
        if (maxReferenceDeviationPercent == null || maxReferenceDeviationPercent.signum() <= 0
                || maxReferenceDeviationPercent.compareTo(new BigDecimal("20")) > 0) {
            throw new IllegalArgumentException("PAPER quote reference deviation must be in (0, 20] percent");
        }
        this.ticks = ticks;
        this.calendar = calendar;
        this.required = required;
        this.maxAgeSeconds = maxAgeSeconds;
        this.maxReferenceDeviationPercent = maxReferenceDeviationPercent;
    }

    public boolean required() {
        return required;
    }

    public long maxAgeSeconds() {
        return maxAgeSeconds;
    }

    public record VerifiedQuote(long instrumentId, BigDecimal price, Instant exchangeAt, String source) {}

    /** Returns the verified server quote or throws {@link ExecutionNotReadyException} with a reason code. */
    public VerifiedQuote verify(long instrumentId, BigDecimal callerReference, Instant now) {
        if (instrumentId <= 0 || now == null) {
            throw notReady("PAPER_QUOTE_INVALID", "Canonical instrument and evaluation time are required");
        }
        if (!calendar.isInsideCashSession(now)) {
            throw notReady("PAPER_QUOTE_SESSION_CLOSED", "PAPER equity fills require an open cash session");
        }
        var byInstrument = ticks.lastFor(List.of(instrumentId));
        if (byInstrument == null || byInstrument.isEmpty()) {
            throw notReady("PAPER_QUOTE_MISSING", "No server live quote for the order instrument");
        }
        if (byInstrument.size() != 1 || !byInstrument.containsKey(instrumentId)) {
            throw notReady("PAPER_QUOTE_MISMATCH", "Server quote does not belong to the order instrument");
        }
        MarketLastTickStore.LastTick tick = byInstrument.get(instrumentId);
        if (tick == null || tick.ltp() == null || tick.ltp().signum() <= 0 || tick.exchangeAt() == null) {
            throw notReady("PAPER_QUOTE_INVALID", "Server quote has no positive price or exchange timestamp");
        }
        if (tick.exchangeAt().isAfter(now.plus(FUTURE_TOLERANCE))) {
            throw notReady("PAPER_QUOTE_FUTURE", "Server quote exchange timestamp is in the future");
        }
        if (!calendar.isInsideCashSession(tick.exchangeAt())) {
            throw notReady("PAPER_QUOTE_OUTSIDE_SESSION", "Server quote was not traded in the cash session");
        }
        if (Duration.between(tick.exchangeAt(), now).getSeconds() > maxAgeSeconds) {
            throw notReady("PAPER_QUOTE_STALE", "Server quote is older than " + maxAgeSeconds + " seconds");
        }
        if (callerReference != null && callerReference.signum() > 0) {
            BigDecimal deviation = callerReference.subtract(tick.ltp()).abs()
                    .multiply(BigDecimal.valueOf(100)).divide(tick.ltp(), 6, RoundingMode.HALF_UP);
            if (deviation.compareTo(maxReferenceDeviationPercent) > 0) {
                throw notReady("PAPER_QUOTE_REFERENCE_MISMATCH",
                        "Order reference price deviates from the server quote beyond the allowed band");
            }
        }
        return new VerifiedQuote(instrumentId, tick.ltp(), tick.exchangeAt(), SOURCE);
    }

    private static ExecutionNotReadyException notReady(String code, String message) {
        return new ExecutionNotReadyException(code, message);
    }
}
