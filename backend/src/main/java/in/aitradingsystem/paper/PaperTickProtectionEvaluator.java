package in.aitradingsystem.paper;

import in.aitradingsystem.marketdata.MindEquityDataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/**
 * Pure PAPER protection observation, not an order or position-state update.
 * Caller supplies an authorized, current persisted position and verified roster key.
 * No database, broker, executor, or network calls on the price-event path.
 */
public final class PaperTickProtectionEvaluator {
    public enum Status { INVALID, STALE, NO_TRIGGER, STOP_LOSS, TARGET, TRAILING_STOP }
    public record Reading(Status status, BigDecimal price, Instant tradedAt) {
        public boolean triggered() {
            return status==Status.STOP_LOSS || status==Status.TARGET || status==Status.TRAILING_STOP;
        }
    }

    public Reading evaluate(AutomatedPaperPositionRepository.MonitoredPosition position,
            String verifiedKey, MindEquityDataSource.Tick tick, Instant now, Duration maxAge) {
        if(position==null || verifiedKey==null || verifiedKey.isBlank() || tick==null
                || now==null || maxAge==null || maxAge.isNegative() || maxAge.isZero()
                || position.instrumentId()==null || position.instrumentId()<1
                || position.quantity()<=0 || !"NSE".equals(position.exchange())
                || position.positionUpdatedAt()==null || position.positionUpdatedAt().isAfter(now)
                || tick.instrumentId()!=position.instrumentId()
                || !verifiedKey.equals(tick.instrumentKey()) || tick.price()==null || tick.price().signum()<=0
                || tick.tradedAt()==null || tick.feedAt()==null || tick.receivedAt()==null
                || tick.tradedAt().isAfter(tick.feedAt()) || tick.feedAt().isAfter(tick.receivedAt())
                || tick.receivedAt().isAfter(now)
                || !positiveOrAbsent(position.stopLoss()) || !positiveOrAbsent(position.targetPrice())
                || !positiveOrAbsent(position.effectiveProtectiveStop()))
            return new Reading(Status.INVALID,null,null);
        if(tick.tradedAt().isBefore(position.positionUpdatedAt())
                || Duration.between(tick.tradedAt(),now).compareTo(maxAge)>0)
            return new Reading(Status.STALE,null,null);
        if(position.trailingStopPercent()!=null && (position.effectiveProtectiveStop()==null
                || position.highWaterMark()==null || position.highWaterMark().signum()<=0
                || position.highWaterAt()==null || position.highWaterAt().isAfter(tick.tradedAt())
                || position.trailingStopPercent().compareTo(TrailingProtectionPolicy.MIN_PERCENT)<0
                || position.trailingStopPercent().compareTo(TrailingProtectionPolicy.MAX_PERCENT)>0))
            return new Reading(Status.INVALID,null,null);
        // Match the existing monitor priority. Trailing state is read-only here:
        // advancing a high-water mark requires a separate authoritative persisted update.
        var price=tick.price();
        Status status=Status.NO_TRIGGER;
        if(position.stopLoss()!=null && price.compareTo(position.stopLoss())<=0)
            status=Status.STOP_LOSS;
        else if(position.targetPrice()!=null && price.compareTo(position.targetPrice())>=0)
            status=Status.TARGET;
        else if(position.trailingStopPercent()!=null && price.compareTo(position.effectiveProtectiveStop())<=0)
            status=Status.TRAILING_STOP;
        return new Reading(status,price,tick.tradedAt());
    }

    private static boolean positiveOrAbsent(BigDecimal value) {
        return value==null || value.signum()>0;
    }
}
