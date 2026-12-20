package in.aitradingsystem.tradingrooms;

import java.util.List;

/**
 * Which option structures the NIFTY PAPER basket worker can actually route to
 * entry, and why the others cannot. "Connected" means a code path from signal
 * to basket entry exists; it is not evidence of a verified live-market fill.
 */
final class MindOptionStrategyCatalog {
    private MindOptionStrategyCatalog() {}

    record Entry(String strategyId,String name,String status,String reason) {}

    static final String CONNECTED="CONNECTED_TO_PAPER_BASKET_WORKER";
    static final String MARGIN_GATED="CONNECTED_MARGIN_PAPER_FLAG_REQUIRED";
    static final String BLOCKED="NOT_EXECUTABLE";

    static final List<Entry> ENTRIES=List.of(
        new Entry("strategy.STR-181","Long Call",CONNECTED,null),
        new Entry("strategy.STR-182","Long Put",CONNECTED,null),
        new Entry("strategy.STR-183","Bull Call Spread",CONNECTED,null),
        new Entry("strategy.STR-184","Bear Put Spread",CONNECTED,null),
        new Entry("strategy.STR-185","Bull Put Spread",CONNECTED,null),
        new Entry("strategy.STR-186","Bear Call Spread",CONNECTED,null),
        new Entry("strategy.STR-187","Protective Put",CONNECTED,"POSITIONAL_PAPER_RESERVED_NSE_EQUITY_LOT_REQUIRED"),
        new Entry("strategy.STR-188","Covered Call",MARGIN_GATED,"POSITIONAL_PAPER_RESERVED_NSE_EQUITY_LOT_AND_MARGIN_REQUIRED"),
        new Entry("strategy.STR-189","Collar",MARGIN_GATED,"POSITIONAL_PAPER_RESERVED_NSE_EQUITY_LOT_AND_MARGIN_REQUIRED"),
        new Entry("strategy.STR-190","Call Ratio Spread (1x2)",MARGIN_GATED,"UNBOUNDED_TAIL_BROKER_MARGIN_AND_VERIFIED_HIGH_IV_REQUIRED"),
        new Entry("strategy.STR-191","Put Ratio Spread (1x2)",CONNECTED,"HIGH_IV_RANK_REQUIRED_AND_USUALLY_EXCEEDS_RISK_BUDGET"),
        new Entry("strategy.STR-192","Long Straddle",CONNECTED,null),
        new Entry("strategy.STR-193","Long Strangle",CONNECTED,null),
        new Entry("strategy.STR-194","Short Straddle",MARGIN_GATED,null),
        new Entry("strategy.STR-195","Short Strangle",MARGIN_GATED,null),
        new Entry("strategy.STR-196","Iron Condor",CONNECTED,null),
        new Entry("strategy.STR-197","Iron Butterfly",CONNECTED,null),
        new Entry("strategy.STR-198","Long Call Butterfly",CONNECTED,null),
        new Entry("strategy.STR-199","Calendar Spread",MARGIN_GATED,null),
        new Entry("strategy.STR-200","Call Diagonal",MARGIN_GATED,null),
        new Entry("strategy.STR-201","IV Rank Reversal",CONNECTED,"VERIFIED_200_SESSION_IV_REVERSAL_AND_BOUNDED_STRUCTURE_REQUIRED"),
        new Entry("strategy.STR-202","Event Volatility Crush",CONNECTED,"POSITIONAL_NIFTY_VERIFIED_HIGH_IV_ATTESTED_FUTURE_EVENT_BOUNDED_CONDOR"),
        new Entry("experimental.PUT_DIAGONAL","Put Diagonal",MARGIN_GATED,null),
        new Entry("experimental.CALL_BACKSPREAD","Call Backspread",CONNECTED,null),
        new Entry("experimental.PUT_BACKSPREAD","Put Backspread",CONNECTED,null),
        new Entry("experimental.CALL_BROKEN_WING_BUTTERFLY","Call Broken-Wing Butterfly",CONNECTED,null),
        new Entry("experimental.PUT_BROKEN_WING_BUTTERFLY","Put Broken-Wing Butterfly",CONNECTED,null));
}
