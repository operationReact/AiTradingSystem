# MintTick intraday production tracker

Persistent checkpoint for intraday equity PAPER certification, then LIVE readiness.
Update this file in the same PR as each completed item. A new session resumes from here.
Scope: intraday cash equity only (NSE/BSE). Swing, positional and F&O are out of scope.

## Status legend
- DONE: implemented and verified with evidence cited below.
- PARTIAL: code exists, verification incomplete.
- BLOCKED: needs an external action or input (named below).
- OPEN: not started.

## Phase 1: production verification
| Item | Status | Evidence / blocker |
|---|---|---|
| Release of PR #2108 to `main` | DONE | merged `6696ceb`; approval `ad0fe79` (PR #2111) |
| Deploy run for `ad0fe79` | DONE | run 46229728399 completed success; includes Gemini verification |
| Running backend SHA is `ad0fe79` | DONE (as of deploy) | verified via SSM before later `main` commits |
| Flyway V144 applied, 0 failed | DONE (as of deploy) | `flyway_schema_history` rank 141 = version 144, success |
| Policy version 1 approved, values match approval | DONE (as of deploy) | 50000 / 10000 / 10 / 2000, `APPROVED` |
| Current production SHA after later `main` commits (`a5e5676`, PR #2120) | BLOCKED | AWS credentials expired and `AWS_MCP` connector needs re-authorization by the account owner |
| Angel One IP registration (`3.108.130.17`) | BLOCKED | needs SmartAPI console confirmation with a reference and date |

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
| Total intraday strategies found | 5 | scanner registry only; catalogue audit of the remaining repository is **not yet complete** |
| Implemented | 5 | code present |
| Historically evaluated | not established | replay and walk-forward tests exist for the opening-range path (`MindOpeningRangeReplayServiceTest`, `MindOrbWalkForwardServiceTest`); no evidence record produced |
| Historically certified | 0 | no certification record found |
| PAPER-ready | 0 | not established; no verified PAPER cycle evidence |
| LIVE-ready | 0 | not established; LIVE dispatch is disabled and gated |
| Blocked | 5 | no certification evidence; see Phase 3 |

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
