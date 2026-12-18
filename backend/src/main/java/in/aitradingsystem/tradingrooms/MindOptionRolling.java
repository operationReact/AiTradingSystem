package in.aitradingsystem.tradingrooms;

import java.time.*;

/**
 * Expiry roll policy for SWING rooms (opt-in). On a single-expiry basket's expiry
 * day, from 14:40 IST, the basket is closed normally and a one-time intent lets
 * the same strategy on the same underlying re-enter on the next listed expiry,
 * through every normal entry gate, until 14:55 IST. Cross-expiry and physically
 * settled baskets are never rolled; a roll is never chained more than once.
 */
final class MindOptionRolling {
    private MindOptionRolling() {}
    static final LocalTime ROLL_FROM=LocalTime.of(14,40);
    static final LocalTime ENTRY_CUTOFF=LocalTime.of(14,55);

    static boolean shouldRoll(String focus,String strategy,boolean physical,boolean alreadyRolled,LocalDate expiry,ZonedDateTime local){
        if(!"SWING".equals(focus)||physical||alreadyRolled||expiry==null||local==null)return false;
        if(MindOptionBasketService.crossExpiry(strategy))return false;
        return expiry.equals(local.toLocalDate())&&!local.toLocalTime().isBefore(ROLL_FROM)&&local.toLocalTime().isBefore(ENTRY_CUTOFF);
    }
    static Instant intentExpiry(ZonedDateTime local){
        return local.toLocalDate().atTime(ENTRY_CUTOFF).atZone(local.getZone()).toInstant();
    }
}
