package in.aitradingsystem.tradingrooms;

import java.time.Instant;
import in.aitradingsystem.marketdata.MarketSessionCalendar;

/** Conservative forward-test rules, not fitted or claimed profitable. */
final class MindOptionExitPolicy {
    private MindOptionExitPolicy(){}
    // Immutable, versioned PAPER hypotheses; never auto-promoted or used for LIVE.
    record Profile(String name,int targetBps,int stopBps,int activationBps,int givebackBps) {
        String snapshot(){return "v1:"+name+":"+targetBps+":"+stopBps+":"+activationBps+":"+givebackBps;}
        boolean trailing(long basis,long peak,long pnl){
            return basis>0&&peak>0&&pnl<=peak&&reaches(peak,basis,activationBps)
                &&java.math.BigDecimal.valueOf(peak).subtract(java.math.BigDecimal.valueOf(pnl))
                    .multiply(java.math.BigDecimal.valueOf(10000))
                    .compareTo(java.math.BigDecimal.valueOf(basis).multiply(java.math.BigDecimal.valueOf(givebackBps)))>=0;
        }
    }
    static final Profile LEGACY=new Profile("LEGACY",1500,800,1000,500);
    static final Profile DIRECTIONAL=new Profile("DIRECTIONAL",1500,800,1000,500);
    static final Profile RANGE=new Profile("RANGE",1000,700,700,350);
    static final Profile EXPANSION=new Profile("EXPANSION",2000,800,1200,600);
    static final Profile CROSS_EXPIRY=new Profile("CROSS_EXPIRY",1000,600,700,350);
    /** Single bought call or put, intraday: 25% premium stop, then held to the 15:15 cut-off. A long option
     * pays through occasional large moves, so there is no fixed target and no trailing exit. */
    static final Profile LONG_PREMIUM=new Profile("LONG_PREMIUM",100000,2500,100000,100000);
    static final java.util.Set<String> SINGLE_LONG=java.util.Set.of("strategy.STR-181","strategy.STR-182");
    static Profile choose(String strategy,String regime,boolean intraday){
        return intraday&&SINGLE_LONG.contains(strategy)?LONG_PREMIUM:choose(strategy,regime);
    }
    static Profile choose(String strategy,String regime){
        if(MindOptionIvRankExecution.ID.equals(strategy))return MindOptionIvRankExecution.HIGH.equals(regime)?RANGE:EXPANSION;
        return choose(strategy);
    }
    static final Profile EQUITY_OVERLAY=new Profile("EQUITY_OVERLAY",1500,800,1000,500);
    static final Profile EVENT_CRUSH=new Profile("EVENT_CRUSH",1000,700,700,350);
    static Profile choose(String strategy){
        if(MindOptionStrategyResearch.CONTEXT.contains(strategy))return EQUITY_OVERLAY;
        if(MindOptionEventForward.ID.equals(strategy))return EVENT_CRUSH;
        if(MindOptionStrategyResearch.crossExpiry(strategy))return CROSS_EXPIRY;
        if(MindOptionStrategyResearch.RANGE.contains(strategy))return RANGE;
        if(MindOptionStrategyResearch.EXPANSION.contains(strategy))return EXPANSION;
        if(MindOptionStrategyResearch.UP.contains(strategy)||MindOptionStrategyResearch.DOWN.contains(strategy))return DIRECTIONAL;
        return LEGACY;
    }
    static Profile restore(String snapshot){
        if(snapshot==null)return LEGACY;
        for(var p:java.util.List.of(LEGACY,DIRECTIONAL,RANGE,EXPANSION,CROSS_EXPIRY,EQUITY_OVERLAY,EVENT_CRUSH,LONG_PREMIUM))
            if(p.snapshot().equals(snapshot))return p;
        throw new IllegalStateException("UNKNOWN_OPTION_EXIT_PROFILE");
    }
    private static boolean reaches(long value,long basis,int bps){
        return java.math.BigDecimal.valueOf(value).multiply(java.math.BigDecimal.valueOf(10000))
            .compareTo(java.math.BigDecimal.valueOf(basis).multiply(java.math.BigDecimal.valueOf(bps)))>=0;
    }
    static String priceReason(Profile profile,long basis,long pnl){
        if(basis<=0)return null;
        if(reaches(pnl,basis,profile.targetBps()))return "OPTIONS_PROFIT_TARGET";
        if(java.math.BigDecimal.valueOf(pnl).multiply(java.math.BigDecimal.valueOf(10000))
            .compareTo(java.math.BigDecimal.valueOf(basis).multiply(java.math.BigDecimal.valueOf(-profile.stopBps())))<=0)
            return "OPTIONS_STOP_LOSS";
        return null;
    }
    static final java.time.Duration PRICE_EXIT_CONFIRMATION=java.time.Duration.ofSeconds(6);
    /** Leg prices from slightly different moments can briefly show a profit or loss that never existed,
     * so a price exit must hold across several checks (the worker runs about every two seconds). */
    static boolean priceExitConfirmed(Instant breachedSince,Instant now){
        return breachedSince!=null&&java.time.Duration.between(breachedSince,now).compareTo(PRICE_EXIT_CONFIRMATION)>=0;
    }
    /** Round-trip trading cost may use at most this share of the basket's risk. */
    static final int MAX_ROUND_TRIP_COST_BPS=1500;
    static boolean affordable(long basis,long roundTripCost){
        return basis>0&&roundTripCost>=0&&!(roundTripCost>0&&java.math.BigDecimal.valueOf(roundTripCost)
            .multiply(java.math.BigDecimal.valueOf(10000)).compareTo(
                java.math.BigDecimal.valueOf(basis).multiply(java.math.BigDecimal.valueOf(MAX_ROUND_TRIP_COST_BPS)))>0);
    }
    /** The target needs real profit after every cost. The stop reacts to the market moving against the
     * basket: spread and charges are owed from the first second and must not trigger it by themselves. */
    static String priceReason(Profile profile,long basis,long netPnl,long roundTripCost){
        if("OPTIONS_PROFIT_TARGET".equals(priceReason(profile,basis,netPnl)))return "OPTIONS_PROFIT_TARGET";
        String market=priceReason(profile,basis,Math.addExact(netPnl,Math.max(0,roundTripCost)));
        return "OPTIONS_STOP_LOSS".equals(market)?market:null;
    }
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
        return adverseRegime(strategy,entryRegime,reason);
    }
    static boolean adversePositional(String strategy,String entryRegime,String reason,Instant bar,Instant observed,Instant entered,Instant now,MarketSessionCalendar calendar){
        if(entryRegime==null||reason==null||bar==null||observed==null||entered==null||now==null
            ||!bar.isAfter(entered)||bar.isAfter(observed)||observed.isAfter(now)
            ||observed.isBefore(now.minusSeconds(600))||!MindOptionForwardPlan.latestPriorSession(bar,now,calendar))return false;
        return adverseRegime(strategy,entryRegime,reason);
    }
    private static boolean adverseRegime(String strategy,String entryRegime,String reason){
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
