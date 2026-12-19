# Mind independent analysis boundary

Mind evaluates the market without account mode, balances, orders, execution approval or room configuration. Trading execution remains a separate consumer. No real-money dispatch flags or broker risk controls are changed.

## Independent engine coverage

- Intraday equity: existing live source-authorized scanner; accepted directional observations only are retained by its existing signal ledger.
- Swing equity: the existing premarket research scheduler (enabled by default, requires configured roster) uses the already-stored daily candles and all registered swing evaluators. The independent daily pass includes missing-history outcomes for the selected roster.
- Positional equity: separate experimental 50/200-session trend evaluator; same daily scan and quality gates. It is not a claim that every catalogue positional strategy is implemented.
- Options intraday and positional: directional observations plus 27 listed structure/filter assessments, per configured underlying (NIFTY and three additional index keys by default, cap 8; keys must resolve in the real listed universe). The positional regime uses 12 completed trading sessions, separate uncalibrated daily-scale heuristics; no intraday regime is reused for overnight analysis. Quotes, Greeks, matching expiry/strikes, spread/depth, existing IV context and known operator-attested events are checked without execution eligibility. The 30-day IV rank is NIFTY-specific; unavailable rank blocks relevant short-premium strategies. Covered calls/protective puts/collars require ownership; unbounded call ratio and event-IV crush require separate validated models. Those remain explicit blocks. Data/coverage is not fabricated.
- Futures: all eleven existing evaluator IDs are represented; nine market-derived evaluations are invoked, two account-context-dependent assessments (cash/futures feasibility and index hedge) explicitly abstain. Liquidity pass is context, not an entry signal.
- Multibagger: local Trendlyne fundamental quality screening across up to 2,000 stored stocks, once per trading day; full metric coverage and current provider date required. No extra paid refresh; automated enrichment uses research signals rather than room holdings.

V186 retains independent directional observations. V187 adds immutable-by-use generic observations with idempotent insert and a unified read-only observation view including daily scan outcomes. The owner-only /api/customer/mind/v1/analysis returns bounded recent decisions (40 per engine), per-strategy and per-engine activity. Flutter displays independent observations, explanations, feed status and counts; no fills or profits. Counts are observations, not distinct trades or demonstrated prediction accuracy. Existing account-specific adapters and historical records remain outside the production Mind workspace.

## Verification
New tests cover strategy routing, daily trend, missing fundamentals, futures status classification and database idempotency; Flutter tests cover the independent contract and decision explanation. Full Spring, PostgreSQL and all three Flutter platform checks are required before deployment. Live source entitlements/configuration and market-session evidence remain to be verified. No claims of profitability or automatic execution readiness.
