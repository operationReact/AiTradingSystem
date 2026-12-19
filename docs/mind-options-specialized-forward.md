# Specialized options forward-test support

STR-190: exact listed long lower call / short two higher calls. PAPER only, verified high IV, bullish regime, no physical-delivery stocks, current verified broker margin and explicit +20% upside stress reserve. Unlimited upside loss remains possible; this is not a maximum-loss claim. Risk/debt and fresh quote gates remain in force.

STR-201: independently verified 200-session constant-tenor IV reversal only. High-IV pullback selects bounded iron condor, low-IV rebound selects long straddle, using actual listed contracts; pre-fill evidence and structure are revalidated. No data rights are enabled or simulated. Both are new forward-test hypotheses; evidence collection is required.

Learning: reconciled closed baskets scoped by room, regime and immutable policy; 30 training and 15 later-session validation observations must agree. Capped +/-10 priority points, chronological exploration remains, no change to rules, risk or size. The adjustment is snapshotted at entry.

Remaining guarded boundaries: covered call/protective put/collar need an actual reserved equity inventory and atomic multi-asset ledger. STR-202's existing retrospective event observation cannot authorize a prospective entry. Live proposals remain read-only; real-money orders are not enabled.
