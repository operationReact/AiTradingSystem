# MintTick Swing — Operationalising the 8 Strategies (2026-11-28, session 2)

Branch `ccr-fb98c349-uxw5hp` rebased onto current `origin/dev` (`d65132c`). This session makes the
eight committed swing strategies runnable through a daily, data-backed research workflow and a
generic cost-aware backtest runner, and verifies the live data state. No `main` merge, no deploy, no
broker/SSM mutation, no LIVE execution, no live orders. All runtime inspection below was read-only.

---

## 1. Branch reconciliation

- Rebased `256fa4e` onto `origin/dev` `d65132c` (dev had 4 new `fno43` ops commits). Clean, no conflicts.
- New work-branch head after adding this session's commit is recorded in the PR; the swing commit is
  now `ce4bf88`-based (rebased) plus this session's commit. All 13 original files preserved; no
  unrelated dev change discarded.

## 2. Catalog truth — UNRESOLVED (not invented)

Notion workspace search found **no page enumerating 142 swing strategy IDs**. The canonical master
plan links `MODELS_AND_STRATEGIES.md` as a relative markdown link that is **neither a committed repo
file nor a standalone Notion page**. Canonical scope remains **232 templates across 20 families**, an
explicit *design inventory*, not executable algorithms. The number **142** is not substantiated by any
accessible authoritative source and has **not** been invented here. Work continues with the 8
committed unique-algorithm swing strategies. Recorded machine-readably in
`docs/strategies/swing-strategy-matrix.v1.json` (`catalogResolution`).

## 3. Live runtime & data state — VERIFIED (read-only, 2026-11-28)

Via SSM on `aitradingsystem-paper-ec2` (`i-09c01b470fb39b85a`, Online):

- Containers: `aitradingsystem-paper-web-1` and `aitradingsystem-paper-backend-1` on image
  **`d241323d684de068c17e3b909ffece42e02fefd7`**; `aitradingsystem-paper-postgres-1` (postgres:16-alpine, healthy).
- Row counts (verified now, not last-known):
  - `market_candle` = **0** (empty at every interval)
  - `research_scan_run` = **0**, `research_scan_candidate` = **0**, `research_scan_outcome` = **0**
  - `candle_backfill_run` = **7, all FAILED**
- **Why the data is empty (exact blocker):** all 7 backfill runs are `FIVE_MINUTE RELIANCE-EQ`
  (2026-11-03→2026-11-17), `fetched_rows=0`, `persisted_rows=0`, `error_code=PROVIDER_UNAVAILABLE`
  ("Market-data provider is unavailable"), started 2026-11-18. **No `ONE_DAY` backfill has ever been
  attempted.** The market-data provider (Angel One SmartAPI) is unavailable to the deployed backend,
  so zero bars have ever been ingested.

Consequence: the swing strategies and the daily scan are implementation-complete and test-verified,
but cannot yet produce real candidates or backtests because there is **no daily OHLCV in the system**.

## 4. Daily-Swing scan path (new) — `SWING` only, `ONE_DAY`

`DailySwingScanService` + `POST /api/research/scans/swing-daily?limit=N`:

- Runs **only** `TradingStyle.SWING` strategies against completed `ONE_DAY` candles. Intraday
  `ResearchScanService` and its freshness rules are untouched (it still rejects `ONE_DAY`).
- **Freshness from the exchange calendar** (`MarketSessionCalendar`): the latest daily bar must match
  the most recent *completed* cash session on/before the cutoff; an older latest bar → `STALE_DATA`.
  Intraday candle-freshness rules were **not** weakened.
- Reuses instrument identity, the candle-quality gate, strategy-config versioning, and candidate
  persistence; records distinct outcomes per strategy: `CANDIDATE`, `NO_SIGNAL`, `NOT_EVALUATED` with
  `NO_CANDLES` / `STALE_DATA` / `INVALID_CANDLE_SERIES` / `QUALITY_GATE_REJECTED` / `INSUFFICIENT_HISTORY`.
- Point-in-time `ScanContext` → no lookahead. No candidate/order is produced when data is unavailable.
- Candidates persist to the **same research tables the MintTick Mind surfaces read**, so results flow
  to the existing decision/history surfaces without new plumbing.

Tests: `DailySwingScanServiceTest` (6) — SWING-only filtering, fresh→candidates, stale→`STALE_DATA`,
empty→`NO_CANDLES`, per-strategy `INSUFFICIENT_HISTORY`, no-swing→empty run.

## 5. Generic strategy-driven backtest runner (new)

`GenericStrategyBacktestEngine` drives **any** `BacktestStrategy` (hence any scanner strategy via
`ScannerBacktestAdapter`), replacing reliance on the SMA-only engine for the swing family:

- **Entry after a completed signal:** evaluate on bars `[0..i-1]`, enter at bar `i` open with slippage.
- **Gaps:** open already at/through stop or target → exit at open (`STOP_LOSS_GAP`/`TAKE_PROFIT_GAP`).
- **Stop and target in one candle:** stop assumed first (conservative).
- **Costs (configurable):** brokerage per leg + sell-side tax (STT proxy) + slippage; India reference
  defaults provided. Liquidity floor skips thin entry bars.
- **No lookahead:** point-in-time `BacktestContext` rejects future candles.
- `GenericBacktestRun` records strategy code+version, dataset version, symbol, universe-as-of,
  evaluation period, cost assumptions, and a **`FIXTURE` vs `REAL_DATA`** label so fixtures are never
  mistaken for real-data evidence. Backtests are research output, never a claim of future profit.

Tests: `GenericStrategyBacktestEngineTest` (6) — entry-after-signal + net<gross costs, both-touched→stop
first, gap-through-stop, signal-recognised-only-after-its-bar (lookahead guard), warmup-window
exclusion, real Donchian strategy through the engine with full provenance.

Walk-forward / OOS: the engine accepts an `evaluationStartInclusive` boundary (warm-up excluded from
the evaluated window), the building block for chronological train/validation/OOS splits.

## 6. Daily-data readiness analyzer (new)

`DailyCoverageAnalyzer` (pure, offline-testable) → `DailyCoverageReport` per instrument: date range,
bar count, expected vs missing trading sessions, duplicate timestamps, chronology, invalid-OHLC bars,
zero-volume bars, stale-vs-calendar, and a `readyForResearch` verdict. Tests: `DailyCoverageAnalyzerTest`
(5) — clean/ready, missing session, duplicate+invalid OHLC, stale, empty.

**Controlled ingestion path (existing, documented):** the golden-source control plane already exists
as schema — provider rights (`V78`), permanent listing identity (`V77`), resumable backfill
jobs/chunks (`V79`), immutable BRONZE/SILVER/GOLD object-manifest custody requiring independent
physical object inspection (`V80`), session evidence (`V81`), vendor-page leases (`V82`). It is
deliberately dormant/unprovisioned (no source grant, credential or S3). `market_candle` (`V8`) is the
canonical engine table. **No rows were promoted this session**; promotion is blocked at the source
(provider unavailable, verified) and by unverified provenance/identity/corporate-actions.

## 7. PAPER workflow & UI

Per the brief, the eight strategies **stay research-only** until data + evaluation gates pass (data is
verified empty). No PAPER connection was wired. The backend already routes daily-swing candidates into
the research tables the Mind surfaces consume; the **Flutter per-strategy status ladder** (Implemented
/ missing-data / data-ready / evaluated / paper-eligible / paper-running, with cutoff, reasons, entry/
stop/target/horizon and cost assumptions) is **not yet rendered** and remains the main UI follow-up.

## 8. Test evidence (commands run this session)

`mvn -q test -Dtest=…` on JDK 21 / Spring Boot 4.1.2 (Testcontainers ITs not run — no Docker-in-this-env):

| Suite | Result |
|---|---|
| `SwingStrategiesTest` | 11 passed |
| `DailySwingScanServiceTest` | 6 passed |
| `GenericStrategyBacktestEngineTest` | 6 passed |
| `DailyCoverageAnalyzerTest` | 5 passed |
| `BacktestStrategySpiTest` | 3 passed (regression) |
| `ResearchScanServiceTest` | 7 passed (regression) |
| `ResearchStrategyControllerTest` | 2 passed (regression) |
| `StrategyRegistryTest`, `ScannerEngineTest`, `ScannerEngineOutcomesTest`, `ExtendedScannerStrategiesTest`, `StrategyHardeningFixtureMatrixTest` | all passed (regression) |

**Not run / not claimed:** full `mvn test` (Testcontainers + Postgres ITs need Docker), any Flutter
build, and any real-data scan/backtest (no daily OHLCV exists).

## 9. Remaining blockers for live-readiness (unchanged gates)

1. **Data (hard blocker):** market-data provider is unavailable (`PROVIDER_UNAVAILABLE`); restore
   provider access/credentials, run a **`ONE_DAY`** backfill, and validate coverage via the analyzer
   before any swing candidate or backtest is real.
2. Import an authoritative enumerated catalog if "142" is to be tracked as a denominator.
3. Validate provenance / listing identity / corporate-action adjustment before promoting to `market_candle`.
4. Render the MintTick Mind per-strategy status ladder (Flutter web/Android/iOS).
5. Only then connect eligible outputs to the PAPER path with risk limits, idempotency and a kill switch.
   LIVE activation stays separately gated.
