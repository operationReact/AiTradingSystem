# MintTick intraday production tracker

Persistent checkpoint for intraday equity PAPER certification, then LIVE readiness.
Update this file in the same PR as each completed item. A new session resumes from here.
Scope: intraday cash equity only (NSE/BSE). Swing, positional and F&O are out of scope.

## Status legend
- DONE: implemented and verified with evidence cited below.
- PARTIAL: code exists, verification incomplete.
- BLOCKED: needs an external action or input (named below).
- OPEN: not started.

## Session 2026-11-29 evidence (verified)

- **Outage and recovery:** a manual Compose restart at 08:54 UTC bypassed `run_paper.sh`, which derives `ANGELONE_CLIENT_MAC_ADDRESS` from the EC2 interface. The backend was down about four minutes. Restored at 08:58 UTC on the same image `a5e56767`; health UP; dispatch `false`.
- **MAC verified independently:** EC2 `DescribeInstances` shows `eni-0c10a1418cb3e3f7d`, MAC `0a:ff:f9:2e:0f:39`, private IP `10.87.0.10`, public IP `3.108.130.17`. This matches the restored value.
- **Persistent deployment fix (PR #2127, merged `d8a7804`):** `run_paper.sh` now runs a mandatory-key preflight before any backup or container change, and restores the previous release if a health gate fails. Contract tests: 21 passing locally. No CI runs on `infra/ec2-paper` for `main`.
- **Session persistence investigation:** broker sessions are in-memory by design (`AngelOneSessionManager`: "never persists"). The Flutter app already auto-restores sessions on sign-in via `connectConfigured()` when the owner's configured login is available. Persisting SmartAPI tokens to disk or DB was rejected: it adds credential-exposure risk for a reconnect that is already automated. Recommendation recorded; no code change.
- **Strategy count (manifest audit):** `capability-manifest.v1.json` lists 49 strategy codes. 43 are F&O. **6 are intraday equity**: `SMA_TREND_VOLUME_V1`, `MA_RECLAIM_V1`, `VWAP_MOMENTUM_V1`, `OPENING_RANGE_BREAKOUT_V1`, `VOLUME_BREAKOUT_V1`, `RSI_REVERSAL_V1`. The five scanner classes plus `SMA_TREND_VOLUME_V1` (`SmaBacktestEngine`, `MindPaperCycleService`) make six implemented intraday strategies. `LiveEquityStrategyProposalService` references all six.
- **Historical data coverage (production, read-only):** `owner_private_intraday_candle` holds 5,678 Angel One candles: FIVE_MINUTE 5,178 (5 symbols, 15 sessions, 2026-11-06 to 2026-11-27, 0 duplicates) and ONE_HOUR 500. There are no 1-, 3-, 10-, 15- or 30-minute series. `market_candle` holds 4 rows. **This is insufficient for certification**: 15 sessions cannot support out-of-sample or walk-forward validation.

## Phase 1: production verification
| Item | Status | Evidence / blocker |
|---|---|---|
| Release of PR #2108 to `main` | DONE | merged `6696ceb`; approval `ad0fe79` (PR #2111) |
| Deploy run for `ad0fe79` | DONE | run 46229728399 completed success; includes Gemini verification |
| Running backend SHA is `ad0fe79` | DONE (as of deploy) | verified via SSM before later `main` commits |
| Flyway V144 applied, 0 failed | DONE (as of deploy) | `flyway_schema_history` rank 141 = version 144, success |
| Policy version 1 approved, values match approval | DONE (as of deploy) | 50000 / 10000 / 10 / 2000, `APPROVED` |
| Current production SHA after later `main` commits | DONE | running `a5e56767` (main head at the time); V144 applied; policy `APPROVED` |
| Angel One IP registration (`3.108.130.17`) | DONE, owner-confirmed | attestation `1c8a5401` recorded with reference stating the owner's confirmation; no console screenshot supplied |
| Read-only Angel One broker validation after reconnection | BLOCKED | requires a reconnect; the auto-restore path or the owner's configured login can supply it |

## Phase 2: intraday strategy audit (repository level)
Verified from code on `main` at `a5e5676`.

### Implemented intraday scanner strategies: 5
All five implement `ScannerStrategy`, are registered via `StrategyRegistry`, use `TradingStyle.INTRADAY` and are **long-only** (`shortCapable = false`).

| Code | Name | Intervals (declared) | Market session required | Min candles |
|---|---|---|---|---|
| OPENING_RANGE_BREAKOUT_V1 | Opening Range Breakout | 1, 3, 5 min | yes | 4 |
| VWAP_MOMENTUM_V1 | VWAP Momentum | 1, 3, 5, 10, 15, 30, 60 min | yes | LOOKBACK |
| VOLUME_BREAKOUT_V1 | Volume Breakout | 1, 3, 5, 10, 15, 30, 60 min | no | LOOKBACK + 1 |
| RSI_REVERSAL_V1 | RSI Reversal | 1, 3, 5, 10, 15, 30, 60 min | no | PERIOD + 2 |
| MA_RECLAIM_V1 | Moving Average Reclaim | 1, 3, 5, 10, 15, 30, 60 min | no | SLOW + 1 |

Consumers of the registry: `ResearchScanService`, `StrategyConfigService`, `ResearchStrategyController`, `ScenarioResearchOrchestrator`.
The Mind capability manifest (`mind/capability-manifest.v1.json`) lists all five codes.

### Status counts (as verified so far)
| Category | Count | Basis |
|---|---|---|
| Total intraday equity strategies | 6 | manifest audit (49 codes; 43 F&O excluded) |
| Implemented | 6 | five scanner classes plus `SMA_TREND_VOLUME_V1` backtest and paper-cycle code |
| Historically evaluated | not established | replay and walk-forward tests exist for the opening-range path (`MindOpeningRangeReplayServiceTest`, `MindOrbWalkForwardServiceTest`); no evidence record produced |
| Historically certified | 0 | no certification record found; data coverage insufficient (see evidence) |
| PAPER-ready | 0 | not established; no verified PAPER cycle evidence |
| LIVE-ready | 0 | not established; LIVE dispatch is disabled and gated |
| Blocked | 6 | no certification evidence; insufficient historical data |

Not yet counted: other repository catalogues (`capability-manifest.v1.json` intraday entries, research modules and Mind replays). These remain OPEN for the next audit pass.

## Phase 3: historical certification
| Item | Status | Blocker |
|---|---|---|
| Genuine intraday candle data for each code's intervals | BLOCKED | verify coverage in production PostgreSQL (needs AWS access) |
| Transaction-cost model (brokerage, STT, exchange, GST, stamp, slippage) | OPEN | implement in the replay path |
| Out-of-sample and walk-forward evaluation | PARTIAL | opening-range walk-forward exists in code; not run on certified data |
| Certification records | OPEN | must not be fabricated; failing strategies stay ineligible |

## Phase 4: Mind and PAPER trading
| Item | Status | Blocker |
|---|---|---|
| Strategy evaluation to PAPER proposal path | PARTIAL | `LiveEquityStrategyProposalService` and PAPER cycle tests exist |
| Entries, exits, stops, targets, sizing, wallet reconciliation, square-off | OPEN | validate end-to-end on PAPER |

## Phase 5: LIVE readiness (non-ordering)
| Item | Status | Notes |
|---|---|---|
| Operator risk policy approval enforced in code | DONE | V144, `approval_status`, version-bound approval (PR #2108) |
| Dispatch flag default off | DONE | `MINTTICK_LIVE_EQUITY_DISPATCH_ENABLED=false` |
| Duplicate prevention, broker reconciliation, emergency stop, protective exits | PARTIAL | claim/idempotency and reconciliation exist; emergency stop and protective-exit coverage not verified |
| Real-money dispatch | GATED | requires Angel One registration evidence and owner go-ahead |

## Phase 6: UI acceptance
| Item | Status | Notes |
|---|---|---|
| Reconnect panel and refresh (PR #2108) | DONE in CI | Flutter analyze, tests and web build passed on `995e790` |
| Deployed UI verification with a customer session | BLOCKED | requires customer session; the web bundle is served and contains the reconnect action |
| Android and iOS acceptance | OPEN | not run |

## Exact external blockers
1. AWS access: the account owner must re-authorize the `AWS_MCP` connector, or refresh credentials, so production can be verified.
2. Angel One: confirm `3.108.130.17` is registered for the platform API key in SmartAPI, and provide a screenshot or reference with date.
3. Customer reconnection: needed after the final restart, before field checks.

## Next actions (no external dependency)
1. Complete the repository-wide intraday catalogue count, including `capability-manifest.v1.json` and research modules.
2. Implement the transaction-cost model in the replay path, with unit tests.
3. Add replay tests that reject look-ahead bias and check out-of-sample separation.
4. Verify PAPER lifecycle tests for stops, targets and square-off on existing code.

## Session 2026-11-29: strategy catalogue audit and data coverage (verified, supersedes counts above)
Verified on `main` at `6a26f107c` (PAPER release of `b6159dd`), repository plus read-only production PostgreSQL. No strategy was certified in this session.

### Exact intraday equity counts
| Category | Count | Codes |
|---|---|---|
| Price strategies with deterministic Java evaluators | 6 | SMA_TREND_VOLUME_V1, OPENING_RANGE_BREAKOUT_V1, VWAP_MOMENTUM_V1, MA_RECLAIM_V1, VOLUME_BREAKOUT_V1, RSI_REVERSAL_V1 |
| News-driven PAPER code | 1 | NEWS_IMPACT_V1 (PAPER cycle and news scanner only; not a price strategy) |
| PAPER-cycle accepted codes | 7 | the six above plus NEWS_IMPACT_V1 (`CustomerMindPaperCycleController`) |
| Scanner `ScannerStrategy` classes | 5 | OPENING_RANGE_BREAKOUT_V1, VWAP_MOMENTUM_V1, VOLUME_BREAKOUT_V1, RSI_REVERSAL_V1, MA_RECLAIM_V1 |
| Mind manifest STRATEGY entries (all markets) | 232 | TESTED 21, DATA_BLOCKED 113, NOT_STARTED 97, RIGHTS_BLOCKED 1; 65 carry an implementation mapping |

The manifest's 232 entries include F&O, options and fundamentals; only the seven codes above are intraday equity.

### Per-strategy readiness matrix (code evidence)
| Code | Evaluator | Historical replay / walk-forward | Out-of-sample | Backtest engine | PAPER cycle | Test files referencing the code | Certified |
|---|---|---|---|---|---|---|---|
| SMA_TREND_VOLUME_V1 | SmaBacktestEngine | WalkForwardValidationService | PaperBacktestValidationService (code only) | yes | yes | 8 files (incl. SmaBacktestEngineTest) | no |
| OPENING_RANGE_BREAKOUT_V1 | scanner class | MindOrbWalkForwardService, MindOpeningRangeReplayService | MindOrbOutOfSampleEvaluator | ScannerBacktestAdapter NOT wired | yes | 7 files | no |
| MA_RECLAIM_V1 | scanner class | MindMaWalkForwardService | MindMaWalkForwardEvaluator | ScannerBacktestAdapter NOT wired | yes | 17 files | no |
| VWAP_MOMENTUM_V1 | scanner class | none | none | NOT wired | yes | 1 file | no |
| VOLUME_BREAKOUT_V1 | scanner class | none | none | NOT wired | yes | 5 files | no |
| RSI_REVERSAL_V1 | scanner class | none | none | NOT wired | yes | 1 file | no |
| NEWS_IMPACT_V1 | news scanner | none | none | n/a | yes | 0 files | no |

### Defects and gaps found
- `ScannerBacktestAdapter` is never constructed in production code, so the five scanner strategies cannot run through the backtest engine. Gap: wiring is missing.
- `PaperBacktestService` supports only `SmaBacktestEngine`.
- VWAP_MOMENTUM_V1, VOLUME_BREAKOUT_V1, RSI_REVERSAL_V1 and NEWS_IMPACT_V1 have no historical replay, walk-forward or out-of-sample evaluator.
- No test file references `NEWS_IMPACT_V1` by name.

### Persisted evaluation evidence (production, read-only counts)
| Table | Rows |
|---|---|
| paper_backtest_run | 0 |
| backtest_walk_forward_run | 0 |
| paper_backtest_validation | 0 |
| mind_paper_cycle | 1 |

No historical evaluation or out-of-sample validation has ever been persisted, so no strategy has a historical evaluation record.

### Historical data coverage (production, read-only)
| Store | Interval | Instruments | Sessions | Candles | Range |
|---|---|---|---|---|---|
| market_candle | ONE_DAY | 5 | 535 | 2,344 | 2024-09-30 to 2026-11-26 (ANGEL_ONE_SMARTAPI) |
| owner_private_intraday_candle | FIVE_MINUTE | 5 symbols | 15 | 5,178 | 2026-11-06 to 2026-11-27 |
| owner_private_intraday_candle | ONE_HOUR | 5 symbols | 15 | 500 | 2026-11-06 to 2026-11-27 |

Only the five symbols in the owner PILOT list have intraday data. `OwnerPrivateIntradayCollector` keeps a rolling 14-day window per symbol and interval by design, which is why coverage is 15 sessions.

### Backfill run history (`candle_backfill_run`)
| Interval | Status | Runs | Persisted rows |
|---|---|---|---|
| ONE_DAY | SUCCEEDED | 354 | 2,397 |
| ONE_DAY | FAILED | 4 | 0 |
| FIVE_MINUTE | FAILED | 7 | 0 |

Failure codes: PROVIDER_UNAVAILABLE 7, NOT_CONFIGURED 3, HTTP_403 1. No intraday backfill has persisted a candle through the generic backfill path.

### Supported intervals
`HistoricalCandleInterval` declares eight intervals (ONE_MINUTE through ONE_DAY). Per-request day limits: FIVE_MINUTE 100, ONE_HOUR 400, ONE_DAY 2000.

### Open items (no certification claimed)
1. Wire `ScannerBacktestAdapter` into a real backtest path, or write engines for VWAP, VOLUME_BREAKOUT, RSI_REVERSAL and NEWS_IMPACT.
2. Expand intraday coverage. Diagnose the PROVIDER_UNAVAILABLE and HTTP_403 backfill failures before scaling; no certification evidence can be generated until coverage exists.
3. Add transaction costs and slippage to every replay path, then run out-of-sample and walk-forward evaluation.
4. Certification stays at 0 until persisted evidence exists for each strategy.

## Session 2026-11-29: implementation progress (evidence)
| Item | Status | Evidence |
|---|---|---|
| Scanner-to-backtest integration (`ScannerBacktestCatalog` + `ScannerBacktestAdapter`) | DONE in code, PR open | PR #2134 (`feat/scanner-backtest-adapter`, commit `cc521a564`) |
| Common intraday historical engine (`StrategyBacktestEngine`) | DONE in code, tests pass locally | `StrategyBacktestEngineTest` 10/10; `SmaBacktestEngineTest` 5/5; `BacktestStrategySpiTest` 3/3 |
| Strategy selection in `PaperBacktestService` | OPEN | needs schema migration for strategy code |
| Persisted historical evaluation results | OPEN | no result persisted; 0 rows in `paper_backtest_run` at audit time |
| News-event evaluation (`NEWS_IMPACT_V1`) | OPEN | no historical news-event evaluator exists |
| Intraday data expansion (`OwnerPrivateIntradayCollector`) | OPEN | root cause of PROVIDER_UNAVAILABLE / HTTP_403 not yet diagnosed |
| First certification | NOT ACHIEVED | no strategy has an accepted certification record |

No certification is claimed. Certification stays at 0 until persisted evaluation records exist and pass the acceptance rules.

## Session 2026-11-29: historical ingestion root causes (verified)
| Code | Where it is produced | Production evidence | Conclusion |
|---|---|---|---|
| PROVIDER_UNAVAILABLE (7 FIVE_MINUTE runs) | `LambdaAngelOneMarketDataProvider`: any Lambda reply with an unlisted reason code becomes this generic code and the Lambda's own reason is dropped | all 7 runs started 2026-11-18 00:08–02:39 UTC, before the current release | Lambda reason was not observable. Path superseded by the owner SSM feed; the reason is now lost by design and must be logged as a code. |
| HTTP_403 (1 daily run) | `AngelOneApiClient.parseHttpResponse`: 403 is classified as RATE_LIMITED, per the in-code note that SmartAPI documents 403 for provider rate limits | 2026-11-29 12:17 UTC, before the 12:19 restart | Provider rate limit, not an entitlement failure. |
| NOT_CONFIGURED (3 daily runs) | `AngelOneSessionManager.requireConfigured`: env-based credentials absent in the running container | 2026-11-29 12:05 UTC | The env-based backfill path has no credentials on PAPER. The owner SSM path is the only configured broker source. |

External reference (SmartAPI forum, read in this session): published `getCandleData` limits are 3 requests/second, 180/minute and 5,000/hour. Users report HTTP 403 "exceeding access rate" and AB1021 at rates well below these caps (forum posts 19204, 19218, 19227; topic 4387). Ingestion must therefore use conservative pacing and cooldown after any 403.

No historical candles were fabricated. The real FIVE_MINUTE dataset is `owner_private_intraday_candle` (5 symbols, 15 sessions). `PaperBacktestService` reads only `market_candle`, so it cannot use that dataset yet.

## Session 2026-11-29: persisted-evaluation pipeline (evidence)
| Item | Status | Evidence |
|---|---|---|
| Merge of PR #2134 (scanner-backtest engine) | MERGED | `main` at `4576e6ce1` |
| PR #2136 (strategy dispatch, V145, owner dataset) | OPEN, CI in progress on head `b81c90f` | CI on `8e699e88e`: V145 applied on fresh PostgreSQL 16 (142 migrations, now at v145); only failure was a fixture gap (quality gate correctly required a complete 75-slot session). Fixed in `8e699e88e`; CI on `0bc0dfda2` reached the persisted run and found a JSON-text assertion issue, fixed in `0bc0dfda2` |
| Owner-private dataset selection with fail-closed access | IN PR #2136 (`b81c90f`) | `OwnerPrivateDatasetIT` (7 tests) and `OwnerPrivateCandleDatasetUnitTest` (4 tests) written; IT runs in CI |
| Evidence endpoint `GET /api/backtests/{id}/evidence` | IN PR #2136 | `OwnerPrivateDatasetIT.boundOwnerEvaluates...` asserts the endpoint |
| Provider failure classification (403 by evidence, AB1021 as rate limit, sanitized codes, rate-limit cooldown) | OPEN PR #2137 (`dbb01d1ad`) | Local: `AngelOneApiClientTest` 20/20, `AngelOneReliabilityControlsTest` 4/4, `AngelOneSessionAndQuoteTest` 15/15 |
| Persisted genuine intraday evaluation | NOT YET | requires PR #2136 merged and deployed, then a run against `owner_private_intraday_candle` (15 sessions, below the 60-session gate) |
| Certification | NONE | 60-session minimum not met; no strategy certified |

No historical result has been fabricated. Certification stays at 0.

## Session 2026-11-29: merges (exact head, verified CI)
| PR | Head merged | Merge commit on main | Verified evidence |
|---|---|---|---|
| #2137 provider failure classification | `dbb01d1addff1a56f67b3d1406ebd98cebb37306` | `7825952325c38dd9bff7795210f923b974649eb7` | backend Testcontainers, ARM image build and vulnerability scan all green |
| #2136 strategy dispatch, V145, owner dataset, evidence endpoint | `7218ce2b7edcc3cb620136a677959aec45976832` | `f18102073907130accd6c6223da00c3823cd62ef` | CI log: BUILD SUCCESS, 3421 tests, 0 failures; StrategyBacktestPersistenceIT 4/4; OwnerPrivateDatasetIT 9/9; OwnerPrivateCandleDatasetUnitTest 4/4 |

Failures found and fixed on the way: owner-dataset scanner runs wrote market-path coverage (fixed in `7218ce2b7`); earlier CI runs found a fixture gap and a JSON-text assertion, both fixed.
Production deployment of these merges: NOT YET. LIVE dispatch remains disabled.
