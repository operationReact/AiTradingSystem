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

## Continuation (2026-12-19): advanced structures, strategy analytics, volatility helpers

Connected to the existing PAPER basket worker (same quote, depth, Greeks, risk-budget, lease and wallet gates; no new execution path):

- `experimental.CALL_BROKEN_WING_BUTTERFLY` (+1 lower, −2 ATM, +1 two strikes up) and `experimental.PUT_BROKEN_WING_BUTTERFLY` (mirror) in the RANGE regime when intelligence is enabled. Net call/put quantity is zero, so the expiry loss stays bounded and is reserved through `FnoBasketPayoff.maxLoss`.
- `strategy.STR-191` 1x2 put ratio in TREND_UP. It scores 0 (not eligible) unless the verified IV rank is at least 70, may open for a small debit or credit, and its full zero-underlying tail is reserved. For normal index lots this exceeds the 10% per-basket risk budget, so it is usually rejected with `BASKET_RISK_BUDGET_EXCEEDED`. It is never sized up to fit.

Not executable, and reported as such:

- Covered call (STR-188), protective put (STR-187) and collar (STR-189): these need owned-equity inventory, stock-option execution and physical settlement, which the NIFTY index basket engine does not have.
- Call ratio (STR-190): net short calls have unbounded risk and are rejected by `FnoBasketPayoff.maxLoss`.

`MindOptionStrategyCatalog` lists every structure with `CONNECTED_TO_PAPER_BASKET_WORKER`, `CONNECTED_MARGIN_PAPER_FLAG_REQUIRED` or `NOT_EXECUTABLE` plus a reason. A unit test checks that the catalogue matches what the planner can actually build. "Connected" means a code path exists. It is not proof of a verified live-market fill.

`GET /api/customer/trading-rooms/{roomId}/mind/fno/paper-automation/strategy-analytics` (same customer/room authorization as `/performance`) returns, per strategy, from closed baskets: net P&L, fees, win rate, profit factor (null when there are no losses), expectancy, maximum drawdown of cumulative realized P&L, mean and standard deviation of return on locked capital, and a per-trade Sharpe-style ratio. Below 30 closed baskets the status is `EXPLORING_INSUFFICIENT_SAMPLE`; at 30 or more it is `SAMPLE_SUFFICIENT_FOR_REVIEW`, never "profitable". This read does not change ranking, sizing or allocation. Open baskets are not marked to market here.

`MindOptionVolatility` provides annualized close-to-close realized volatility (at least 20 closes), the IV-minus-realized premium and an IV trend label (EXPANDING / CONTRACTING / STABLE, at least 10 IV points, 10% relative bands). It is unit-tested but **not yet wired** into entry gates or the intelligence endpoint.

### Still not implemented in this continuation

Delta-neutral hedging trades, gamma scalping, dynamic strike adjustment/rolling and portfolio hedging; stock options, physical settlement and inventory reservation; dynamic multi-index coverage (BANKNIFTY, FINNIFTY, MIDCPNIFTY, stocks); full-chain PCR and max pain; volatility surface; event awareness and the Trendlyne integration; regime-specific analytics (the regime is not stored on basket rows); risk-aware capital allocation; Flutter screens for the new analytics endpoint; and the end-to-end lifecycle, restart and expiry validation. Maven Central is blocked in the workspace used for this change, so the JUnit suite was not run here. Pure-logic checks were run with a standalone `javac` harness, and CI is the authority.

## Position management (B, 2026-12-19): option-leg adjustments on open PAPER baskets

Off by default: `APP_MIND_FNO_ADJUSTMENTS_ENABLED=true` (property `app.mind.fno-adjustments.enabled`) turns it on within the existing basket worker, and it also needs `app.mind.fno-intelligence.enabled`. Brokerage per executed order is `app.mind.fno-adjustments.brokerage-per-order-paise` (default 2000 = Rs 20). No LIVE path, no futures or underlying trades.

`MindOptionPositionManager` decides at most one adjustment per cycle, only for a basket that is not exiting, inside the F&O session before 15:00 IST, using fresh, coherent chain quotes and Greeks of the basket's own expiry:

| Basket | Trigger | Action |
|---|---|---|
| Short straddle/strangle (STR-194/195) | a short leg at or beyond 0.50 delta | **Roll**: buy it back, sell the same type at the listed strike nearest 0.25 delta (0.15–0.40) |
| Short straddle/strangle | net delta 0.35–0.65 lots | **Delta hedge**: buy one lot of the opposite-delta option (0.20–0.60 delta) that best re-centres it |
| Long straddle/strangle (STR-192/193) | net delta beyond 0.35 lots and the winning leg bid above its entry | **Gamma scalp**: sell the winning leg, buy the same type nearest 0.50 delta |

Every adjustment must reduce absolute net delta, keep at most four open legs, never reopen a contract the basket held before, and is capped at three per basket. Above 0.65 lots the existing delta-drift exit still closes the basket. Iron condors and iron butterflies (STR-196/197) are adjusted by rolling the tested vertical: when a short leg reaches 0.50 delta, it and its same-type wing are closed, and a new short nearest 0.25 delta is opened with the next listed strike further out as the new wing. The basket stays at four legs, and net delta must stay within max(current, 0.35 lots). Other structures are not adjusted.

Execution: each traded contract is re-quoted and must match the observation the decision used. The resulting basket is checked by `FnoBasketPayoff.requiredLock` (worst expiry value plus everything already realised) or, for margin structures, by a fresh broker margin estimate. Extra lock comes from virtual cash; if cash is short, nothing is adjusted. The lock is never released mid-life. Each adjustment writes an immutable `mind_option_paper_basket_adjustment` receipt (kind, reason, delta before/after, cash flow, itemised charges, charge-schedule id, lock before/after), marks closed legs with `closed_by_adjustment` and new legs with `opened_by_adjustment`, and updates basket running totals. Cycle events use the new action `ADJUST`.

Charges (`MindOptionChargeSchedule`, id `nse-index-options.2026-04-01`) apply to adjustments only: STT 0.15% of sell premium, exchange 0.03553% of premium (to be checked against NSE/FA/73061), SEBI Rs 10/crore, stamp 0.003% of buy premium, GST 18% on brokerage + exchange + SEBI. Entries and exits still use the existing legacy virtual fee so that historical receipts and the audit stay comparable. Exercise STT and physical delivery are not modelled.

Wallet audit (`CustomerPaperSharedWalletAuditService`): entry and exit arithmetic is checked on original legs only. Adjustment cash flow is re-derived from adjustment-opened and adjustment-closed legs and must equal both the basket totals and the sum of receipts. Realized P&L = entry + exit + adjustment flow − all fees.

Portfolio hedge gate: with adjustments enabled and baskets open, a new entry is refused (`OPTIONS_PORTFOLIO_DELTA_LIMIT`) if it would push the room's net delta beyond one lot and further from zero. If any open leg's delta is unobservable, the entry is refused with `OPTIONS_PORTFOLIO_DELTA_UNAVAILABLE`.

Not done: expiry rolling (cross-expiry baskets still close by the near cutoff), futures-based hedging, stock physical settlement and inventory, adjustments for four-leg structures, and Flutter display of adjustment receipts. No live-market adjustment has been observed.

## Instrument coverage (C, 2026-12-19): any listed option underlying

**Discovery, with nothing hard-coded.** `GET /api/customer/markets/fno/universe/option-underlyings[?kind=INDEX|STOCK]` lists every underlying that has CE/PE contracts in the rights-gated, age-checked Upstox BOD instrument master (`FnoFuturesContractRegistry`). For each one it gives the exchange symbol, INDEX/STOCK, CASH/PHYSICAL settlement, the actual listed expiries and the lot size per expiry. An underlying whose symbol or lot size disagrees across contracts is flagged `AMBIGUOUS_SYMBOL_OR_LOT` rather than guessed. Identity only; no prices.

**PAPER execution on other underlyings.** Opt in with `app.mind.fno-basket-paper.underlyings`: a comma-separated list of Upstox keys, for example `NSE_INDEX|Nifty Bank,NSE_INDEX|Nifty Fin Service,NSE_INDEX|NIFTY MID SELECT`, or stock keys such as `NSE_EQ|<ISIN>`. Up to 8 entries, validated by pattern. NIFTY is always included and its path is unchanged.

- Expiries for non-NIFTY underlyings come from the BOD master's listed CE/PE expiries. Contracts and chain come from `currentFnoOptionContracts`/`currentFnoOptionChain` for that underlying, cached per underlying and expiry. Strikes are the same 24 near-ATM rows with the same freshness, depth and spread gates. Lot size is read per contract.
- Signals: each extra underlying is classified with the same RANGE / TREND / EXPANSION rules on its own same-session 5-minute bars (`intradayFiveMinuteCandles`). Cross-expiry spreads are NIFTY-only. Naked short straddles/strangles are excluded on stocks. The STR-201 IV rank is NIFTY's series, so other underlyings get no IV-rank context, and strategies that require high IV rank (short premium, put ratio) score 0 there.
- One open basket per room, underlying and strategy. Basket rows record `underlying_key`, `underlying_symbol` and `settlement_kind`. The portfolio delta gate is applied per underlying.
- Live quotes for other underlyings exist only if the V3 feed subscribes them. This uses the existing operator-configured `minttick.upstox-fno.auto-expand-underlyings` watchlist expansion. Without it the market reports `NO_FRESH_QUOTES` and no entry is made.

**Settlement.**
- Index options: receipts are now keyed by `(underlying_key, expiry)` (migration V183). The NSE archive importer reads exact `OPTIDX` rows for the basket's own symbol (for example `BANKNIFTY`). Operator attestation accepts optional `underlyingKey`/`underlyingSymbol` (both or neither; default NIFTY) and only for `NSE_INDEX|…` underlyings.
- Stock options (physical settlement): entries need at least two days to expiry. Baskets are force-closed at 15:15 the day before expiry, or at once on expiry day. If a stock basket is still open after expiry it is BLOCKED with `STOCK_OPTION_PHYSICAL_SETTLEMENT_UNSUPPORTED`. It is never booked from a cash price, and a DB constraint forbids it. Delivery obligation, inventory reservation and exercise STT are not simulated.

Not verified: the actual Upstox master values for these indices (keys, `underlying_symbol` spellings such as `BANKNIFTY`/`FINNIFTY`/`MIDCPNIFTY`), V3 entitlement for the extra subscriptions, and any live PAPER entry outside NIFTY. BSE indices (SENSEX, BANKEX) are listed by discovery but not executable: the provider request validator and settlement importer are NSE-only.

## Market intelligence (D), Trendlyne (E), adaptive analytics (F), client (G): 2026-12-19

**D. `GET /api/customer/mind/v1/fno-intelligence` adds** (existing fields unchanged):
- `fullChain`: PCR, max pain, OI change and peak-OI strikes over **every strike** of the cached V2 chain snapshot of the nearest expiry. Status is `FULL_CHAIN_COMPLETE` (OI on at least 95% of strikes) or `FULL_CHAIN_PARTIAL_OI`. It is kept separate from the sampled near-ATM `sampledPcr`/`sampledMaxPain`.
- `surface` and `termStructure`: for up to three listed expiries, IV by strike within ±15% moneyness, ATM IV and 25-delta skew (put IV − call IV, only when both legs are within 0.10 of 25 delta). Term structure is INVERTED / FLAT / CONTANGO from near-minus-far ATM IV with a ±1 vol-point band. This is a readable surface, not a calibrated model.
- `expiryDay`: days to expiry, expiry-day flag, and the ATM straddle as the market-implied move and range (a price, not a forecast).
- `liquidity`: legs, PAPER-eligible legs, median spread (bps) and median top-of-book depth over the 24 near-ATM rows.
- `volatility`: 20-session close-to-close realized volatility from the cached NIFTY daily candles, IV − realized, IV_RICH / IV_NEAR_REALIZED / IV_CHEAP (±20% ratio bands), and an IV trend (EXPANDING / CONTRACTING / STABLE). The trend uses process-local ATM IV observations, one per minute over the last two hours; it resets on restart and is not persisted.
- `events`: always `UNAVAILABLE_NO_VALIDATED_EVENT_FEED`. No time-stamped economic or corporate event source is validated, so nothing is inferred.

**E. Trendlyne.** The PAPER worker reads only already-stored Trendlyne PRO evidence (`trendlyne_stock_metric` via `TrendlyneStockSnapshotService.snapshots`, a DB read with no API call) and evaluates the existing INTRADAY/SWING verdict. A bullish stock-option entry (long call, bull spreads, call backspread, put ratio) is refused with `TRENDLYNE_CAUTION_FOR_BULLISH_STOCK_OPTION` when the verdict is CAUTION. The verdict is not used as a bearish signal, does not apply to index options, and missing/stale evidence never blocks. The effect is recorded on the basket (`trendlyne_effect`). The repository's Trendlyne integration has no validated event, news or corporate-action tool, so event gating stays unimplemented.

**F. Analytics** (`…/paper-automation/strategy-analytics`): per-strategy metrics now include spread cost (half-spread versus the observed mid on every entry, exit and adjustment leg, recorded from V184 on) and adjustment charges. They are split by entry regime (`entry_regime`: RANGE / TREND_UP / TREND_DOWN / EXPANSION / CROSSOVER_CALL / CROSSOVER_PUT; older baskets show UNRECORDED). The response also carries the 50 most recent hedge adjustments and **advisory** capital weights. A strategy is weighted by its per-trade Sharpe only with at least 30 closed baskets, positive expectancy and profit factor above 1; every other strategy keeps an equal exploration floor. These weights are reported, not applied to sizing.

**G. Flutter** (`apps/trading_client`, MintTick Mind F&O PAPER panel):
- Cycle events accept the new `ADJUST` action. Without this, history parsing would have failed after the first adjustment.
- The options card shows full-chain vs sampled metrics, volatility/HV, term structure and surface slices, expiry and execution quality, and event availability.
- A new strategy analytics card shows strategy and regime results, spread cost, advisory weights, recent hedge adjustments and the strategies that are not executable with their reasons.
- Both cards refresh in the background on the existing 12-second cycle. A failed quiet refresh keeps the last verified values, with no screen reload or spinner.
- New tests are in `test/mind_fno_options_analytics_test.dart`. No Flutter SDK was available in this workspace, so neither the Dart analyzer, the tests nor web/Android/iOS builds were run here (per AGENTS.md this is UNVERIFIED, not done).

**Still not implemented:**
- Unrealized P&L of open baskets in the client.
- Expiry rolling, and futures hedges.
- Stock physical delivery and inventory reservation.
- Event-aware gating.
- Persisted IV history for IV expansion.
- BSE index execution.
- Partial-fill modelling: baskets fill all legs atomically or not at all.

## Remaining items implemented (2026-12-19, later)

- **Expiry rolling** (`app.mind.fno-rolling.enabled`, default off; SWING rooms only). From 14:40 IST on a single-expiry, cash-settled basket's expiry day, the basket is closed normally (`BASKET_EXPIRY_ROLL_EXIT`) and a one-time `mind_option_roll_intent` is recorded. Until 14:55 the same strategy and underlying re-enters on the next listed expiry (`BASKET_EXPIRY_ROLL_ENTRY`), re-centred on the new chain's reference spot and subject to every normal entry gate (quotes, Greeks, depth, budget, events, Trendlyne). The new basket records `rolled_from` and is never rolled again. Cross-expiry and physically settled baskets are not rolled.
- **Event calendar.** Operators post events with `POST /api/operator/mind/options/events` (kind, date, optional start time, optional underlying, title, https source; idempotent, conflicts refused) and list them with `GET`. Short-premium and tail-risk structures (short straddle/strangle, put ratio, credit spreads, iron condor/butterfly) are not opened when a market-wide event, or one for the same underlying, falls between today and the basket's expiry (`OPTIONS_EVENT_RISK_WINDOW`). The intelligence endpoint lists the next 14 days of attested events, with status `OPERATOR_ATTESTED_CALENDAR` or `NO_ATTESTED_EVENTS_IN_WINDOW`. No events are scraped or inferred.
- **Depth-aware fills (partial top-of-book liquidity).** Quote closes use the displayed bid/ask size of the same observation. Quantity beyond it walks a synthetic book one tick worse per further displayed-size chunk (one tick worse overall when size is unknown), rounded against the trader. The shortfall is stored per leg (`exit_depth_shortfall`). Baskets still close atomically; entries already require full displayed depth.
- **Persisted IV history.** One ATM IV observation per minute is stored in `mind_option_iv_observation`. The IV trend uses the last 120 observations within 8 hours, so it survives restarts.
- **Unrealized P&L.** `GET …/paper-automation/open-baskets` returns each open basket's legs (hedge legs flagged), current bid/ask and the P&L of closing now at executable quotes after the close fee. Any missing quote makes the mark null, never partial.
- **Stock delivery reservation.** Stock-option baskets reserve 50% (configured, not an exchange margin quote) of uncovered short-put delivery value in addition to the payoff risk. They are still force-closed before expiry, and if still open after expiry they remain BLOCKED rather than simulating delivery.
- **BSE indices.** Well-formed `BSE_FO` rows (`BSE_INDEX|…`/`BSE_EQ|…` underlyings, exchange BSE) are now included in the BOD catalog. Malformed BSE rows are skipped and never fail the NSE catalog. Discovery, expiries, contracts and chains, live-feed subscription, PAPER quotes, candles and regime work for BSE underlyings. Settlement of BSE index options is operator-attested only (`underlyingKey`/`underlyingSymbol`), since the archive importer stays NSE-only. Upstox BSE F&O entitlement and the actual master/V3 behaviour for BSE are unverified.
- **Flutter:** open baskets with per-leg marks, a total unrealized P&L line, and the attested upcoming events in the options card.
- **Tests:** `MindOptionLifecycleModelsTest` (fill model, roll window, event gate, event validation, open marks, delivery reserve); IT cases for open-basket marks without ledger mutation and for idempotent event attestation feeding the gate; a universe test for BSE inclusion; Flutter parsing tests.

Still not done:
- Futures-based hedging.
- Simulating actual stock delivery after expiry.
- Partial basket fills, by design.
- Running the test suites and web/Android/iOS builds, which this workspace cannot do.

## Auto options screen (Flutter, 2026-12-19)

`MindAutoOptionsScreen` (`apps/trading_client/lib/src/features/mintick_mind/presentation/mind_auto_options_screen.dart`) is a full-screen experience. It opens from the new "Auto options · PAPER" launcher at the top of Mind › Futures & Options, and the existing panel stays below it. It follows the clickable design prototype and uses only `MindPalette`/`MintTickPalette` tokens.

- **Header:** PAPER badge, automation ON/STOPPED, last server check, and a stale/reconnecting notice. A room picker appears when there are several rooms.
- **Home:**
  - today's virtual P&L: realized EXIT P&L today from the cycle history, plus the open-basket marks
  - a realized-then-open P&L path
  - context chips: regime, IV vs realized, VIX, days to expiry, term structure, liquidity
  - banners for attested events
  - open-position previews and the latest plain-language actions
  - a Start/Stop button behind a confirm sheet that states that stopping also stops automated exits
- **Positions:** each open basket shows its marked P&L, locked capital and an expiry payoff chart drawn from its actual legs and entry prices, with a NIFTY spot marker taken from the straddle range. Tapping it expands the legs (entry → current executable side), hedge legs, entry regime, mark status and its hedge adjustments.
- **Strategies:** net P&L, win rate, profit factor, expectancy, max drawdown, costs (fees + spread), an exploring progress bar toward the 30-trade minimum, advisory weights (not applied), by-regime results, and the strategies that are not traded automatically, with reasons.
- **Activity:** every cycle tagged ENTER, EXIT, HEDGE, SKIP or BLOCKED, with a plain-language explanation; unknown codes are humanised rather than hidden.
- **Refresh behaviour:**
  - Background refresh every 12 s plus pull-to-refresh.
  - A failed optional read keeps the last verified data; data older than 45 s is marked STALE, and the control is disabled then.
  - Missing marks show "—" or "Mark unavailable", never zero.
- **Tests:** `test/mind_auto_options_screen_test.dart`.
