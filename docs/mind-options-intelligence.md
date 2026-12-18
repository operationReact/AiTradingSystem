# Mind Options Intelligence v1 (experimental PAPER)

This extends the opt-in NIFTY basket worker; it is not a live-order path or a profitability claim. Existing basket and margin flags, wallet checks, PAPER-only scope, subscription authorization and quote freshness remain authoritative. `APP_MIND_FNO_INTELLIGENCE_ENABLED` defaults to true *within* the experimental basket worker, without turning the worker on. Previous baseline behavior remains available when this switch is false. No host setting was changed.

## Inputs and decisions

- V3 option leg bid/ask, exchange and observed timestamps, depth, IV and Greeks. All entry legs must be fresh, jointly coherent and have enough displayed size in the correct direction; missing observations are not substituted. For open baskets, missing Greeks do not prevent a price/expiry/stop exit.
- V2 already-cached identity-joined chain OI, previous OI, sampled PCR, peak call/put OI strike and sampled max pain. These are reference-only: the near-ATM execution sample is at most 24 strikes and the authorized display sample is at most 256. They are not full-chain totals, support/resistance, or expiry forecasts. OI change does not identify long or short positioning.
- The independently authorized STR-201 normalized 30-day IV series determines IV rank and percentile. The existing source validation and minimum 200 aligned sessions are unchanged; unavailable data stays null. No rolling front-expiry IV proxy is represented as 30-day IV rank. No extra historical backfill.
- India VIX has an exact-key provider snapshot parser and a shared 30-second read cache, available only with `MINTTICK_FNO_RESEARCH_INDIA_VIX_RIGHTS_VERIFIED=true`; it is contextual, not a standalone trigger. Missing/stale VIX is not zero. The actual provider entitlement is not verified by this PR.
- Existing crossover, range, expansion research plus a 12-completed-bar directional trend persistence rule (0.35% net move, at least 0.60 path efficiency and matching recent direction). Same-session closed bars only.
- Delta-based selection of listed 15–40 delta OTM short strikes, closest to 25 delta, for strangles and condors. Condor protection uses the next listed outer strike; payoff and budget checks still apply. All neutral baskets gate at 0.35 lots of net delta. Calendars require fresh near/far IV and prefer near IV at least as high as far IV; diagonals require observed term structure. Naked shorts additionally require the verified IV rank above or equal to 70, existing range signal and broker margin enablement. IV rank is not a probability or a sufficient trade condition.

## Forward-paper ranking and management

- Deterministic relative priorities, not predicted returns: low IV rank favors long premium, high IV favors credit spreads, and margin-sensitive shorts remain lower-priority and separately gated. Explore eligible alternatives on 20-second slots rather than repeatedly claiming a single winner.
- Room-local recent realized P&L divided by locked capital (after fees), from up to 30 closed baskets per strategy and the last 90 days. At least 20 outcomes required; median adjustment capped at ±10 priority points. Never bypass a data gate. No sizing increase, machine-learning training or strategy certification.
- Trailing exit: after a marked gain of 10% of locked capital, a drawdown of 5% of locked capital from the marked high-water level triggers an exit. A neutral basket with freshly observed delta drift beyond 0.65 lots is closed, rather than adding a speculative hedge. Existing stop/target, margin, debt, square-off and expiry logic always remain. This is experimental risk reduction, not gamma scalping or delta hedging with new trades.
- Basket records include selection version and integer score, plus trailing high-water P&L. No broker orders or automated LIVE authorization.

## Client

Authenticated read-only `GET /api/customer/mind/v1/fno-intelligence` reuses the display and contract discovery rights gate. The Flutter options panel refreshes the optional metrics concurrently without delaying PAPER room status. Missing/stale values are unavailable, not zeros.

## Still not implemented/verified

Trendlyne event/news gating requires a validated time-stamped event feed and source rights. Full-chain PCR/max pain, volatility surface calibration, delta-hedge trades/gamma scalping/rolling adjustments, portfolio-level risk limits and variable capital allocation are not implemented by this change. Covered-call/protective-put inventory and stock physical settlement, other index/stock execution, actual permissions, margin/clearing source checks, browser/native builds and real PAPER lifecycle remain pending. No current live quotes or account results were verified by this PR. No CI workflow polling or host deployment performed.
