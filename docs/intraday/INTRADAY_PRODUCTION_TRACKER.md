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
