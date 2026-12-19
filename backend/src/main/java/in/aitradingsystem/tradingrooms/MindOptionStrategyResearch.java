package in.aitradingsystem.tradingrooms;

import java.util.List;
import java.util.Set;

/** Regime-to-structure research hypotheses; no room, sizing, execution or performance inputs. */
final class MindOptionStrategyResearch {
    private MindOptionStrategyResearch(){}
    static final List<String> STRATEGIES=java.util.stream.Stream.concat(
        java.util.stream.IntStream.rangeClosed(181,202).mapToObj(i->"strategy.STR-"+i),
        java.util.stream.Stream.of("experimental.CALL_BACKSPREAD","experimental.PUT_BACKSPREAD",
            "experimental.CALL_BROKEN_WING_BUTTERFLY","experimental.PUT_BROKEN_WING_BUTTERFLY","experimental.PUT_DIAGONAL")).toList();
    static final Set<String> CONTEXT=Set.of("strategy.STR-187","strategy.STR-188","strategy.STR-189");
    static final Set<String> RANGE=Set.of("strategy.STR-194","strategy.STR-195","strategy.STR-196","strategy.STR-197",
        "strategy.STR-198","strategy.STR-199","experimental.CALL_BROKEN_WING_BUTTERFLY","experimental.PUT_BROKEN_WING_BUTTERFLY");
    static final Set<String> UP=Set.of("strategy.STR-190","strategy.STR-181","strategy.STR-183","strategy.STR-185","strategy.STR-191",
        "strategy.STR-200","experimental.CALL_BACKSPREAD");
    static final Set<String> DOWN=Set.of("strategy.STR-182","strategy.STR-184","strategy.STR-186",
        "experimental.PUT_BACKSPREAD","experimental.PUT_DIAGONAL");
    static final Set<String> EXPANSION=Set.of("strategy.STR-192","strategy.STR-193");
    static boolean matches(String strategy,String regime){
        return switch(regime){
            case "RANGE"->RANGE.contains(strategy);case "TREND_UP"->UP.contains(strategy);
            case "TREND_DOWN"->DOWN.contains(strategy);case "EXPANSION"->EXPANSION.contains(strategy);default->false;
        };
    }
    static boolean crossExpiry(String id){return Set.of("strategy.STR-199","strategy.STR-200","experimental.PUT_DIAGONAL").contains(id);}
    static boolean stock(String underlying){return underlying.startsWith("NSE_EQ|")||underlying.startsWith("BSE_EQ|");}
}
