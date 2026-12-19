package in.aitradingsystem.tradingrooms;

import java.time.Instant;

/** Conservative forward-test rules, not fitted or claimed profitable. */
final class MindOptionExitPolicy {
    private MindOptionExitPolicy(){}
    static String priceReason(long basis,long pnl){
        if(basis<=0)return null;
        // Existing 15% target / 8% loss retained for comparability.
        if(!CustomerMindFnoPaperCycleService.shouldExit(basis,pnl,false,false))return null;
        return pnl<0?"OPTIONS_STOP_LOSS":"OPTIONS_PROFIT_TARGET";
    }
    static boolean adverse(String strategy,String entryRegime,String reason,Instant bar,Instant observed,Instant entered,Instant now){
        if(entryRegime==null||reason==null||bar==null||observed==null||entered==null
            ||!bar.isAfter(entered)||bar.isAfter(observed)||observed.isAfter(now)
            ||bar.isBefore(now.minusSeconds(300)))return false;
        if(!reason.startsWith("REGIME_NOT_MATCHED: "))return false;
        String next=reason.substring("REGIME_NOT_MATCHED: ".length());
        if(!MindOptionStrategyResearch.matches(strategy,entryRegime))return false;
        return switch(entryRegime){
            case "TREND_UP" -> "TREND_DOWN".equals(next);
            case "TREND_DOWN" -> "TREND_UP".equals(next);
            case "RANGE" -> "TREND_UP".equals(next)||"TREND_DOWN".equals(next)||"EXPANSION".equals(next);
            default -> false;
        };
    }
}
