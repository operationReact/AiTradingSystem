package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict;
import java.util.Set;

/**
 * Uses already-stored Trendlyne PRO evidence (scores, RSI, durability; no new
 * API calls) as a veto on bullish stock-option PAPER entries. Trendlyne's verdict
 * describes going long the stock, so it never triggers a trade, is not used as a
 * bearish signal, and does not apply to index options. Missing or stale evidence
 * is recorded, not substituted.
 */
final class MindOptionTrendlyneGate {
    private MindOptionTrendlyneGate() {}
    static final Set<String> BULLISH=Set.of("strategy.STR-181","strategy.STR-183","strategy.STR-185",
        "experimental.CALL_BACKSPREAD","strategy.STR-191");
    record Decision(String effect,boolean block,String reason) {}

    static Decision decide(String strategy,boolean stock,TrendlyneResearchVerdict.Verdict verdict){
        if(!stock)return new Decision("NOT_APPLICABLE",false,null);
        if(verdict==null||verdict.effect()==null)return new Decision("MISSING",false,"TRENDLYNE_EVIDENCE_UNAVAILABLE");
        var effect=verdict.effect().name();
        if(BULLISH.contains(strategy)&&verdict.effect()==TrendlyneResearchVerdict.Effect.CAUTION)
            return new Decision(effect,true,"TRENDLYNE_CAUTION_FOR_BULLISH_STOCK_OPTION");
        return new Decision(effect,false,null);
    }
}
