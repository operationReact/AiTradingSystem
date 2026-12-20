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
    /** Forward-room rollover must use a newly evaluated exact, later listed single-expiry
     * plan; the ordinary execution path still performs its full current quote/risk validation. */
    static boolean forwardCandidate(LocalDate oldExpiry,Instant created,Instant expires,Instant evaluated,Instant now,
            java.util.List<LocalDate> dates){
        return oldExpiry!=null&&created!=null&&expires!=null&&evaluated!=null&&now!=null
            &&!evaluated.isBefore(created)&&!evaluated.isAfter(now)&&now.isBefore(expires)
            &&dates!=null&&dates.size()==1&&dates.getFirst().isAfter(oldExpiry);
    }

}
