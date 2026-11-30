# Intraday certification protocol — version p00-03.v1 (PROVISIONAL)

Addresses P00-03. This is the versioned procedure the P02-03 orchestrator runs and the P02-06 registry records against. It is **provisional**: it defines the *evaluation procedure and disposition semantics*, not an approved profitability threshold. No profitability gate is frozen until the owner approves one; until then the orchestrator never emits a profitability-based FAIL.

Policy version string consumed by the orchestrator and stored per evaluation: `p00-03.v1`. The version is passed in, never hardcoded in the engine.

## Required evaluation steps (per strategy, per dataset)
1. **Implementation present** — a registered evaluator for the strategy code. Absent → `BLOCKED(UNSUPPORTED_STRATEGY)`.
2. **Historical backtest** — via `PaperBacktestService` (reused engine), with brokerage, STT, slippage and point-in-time liquidity already modelled. Data/quality failure → `BLOCKED(<upstream code>)`.
3. **Coverage gate** — at least `PaperBacktestService.CERTIFICATION_MIN_SESSIONS` (60) **actually covered** trading sessions for the instrument/interval/range, measured from stored candles (not assumed). Below → `BLOCKED(COVERAGE_BELOW_MINIMUM_SESSIONS)`.
4. **Out-of-sample / walk-forward** — via `WalkForwardValidationService` (reused). Failure to run → `BLOCKED(<code>)`.

## Disposition semantics (recorded in the registry)
- `PASS` — all four steps completed with evidence. **This means "evaluated with evidence", not "profitable".**
- `BLOCKED` — a data, coverage or implementation precondition prevented completion; the exact code is recorded.
- `FAIL` — **reserved**. Only a future, owner-approved profitability/robustness gate may emit it. This protocol version does not define one, and nothing fabricates thresholds.
- `EXPIRED` — a previously recorded evaluation past its recertification window (P11).

## Executability (enforced by the P02-06 gate, not by certification alone)
- A strategy is **PAPER-executable** only when `certification_status = PASS`, `paper_ready = true`, and `data_readiness = READY`.
- **LIVE-executable** additionally requires `live_ready = true`, which this protocol never sets automatically — LIVE readiness stays a separate, operator-gated decision (P08-06).
- Uncertified or ineligible strategies are never executable. Research-only visibility remains.

## Untouched holdout
The out-of-sample window is produced by `WalkForwardValidationService`'s rolling train/validate split; the validation segments are never used for training within a fold. A dedicated frozen final holdout partition (distinct from walk-forward validation) and its stable identifier remain to be defined and approved before any `FAIL`/profitability gate is activated.

## Evidence
Each evaluation records: policy version, backtest run id, walk-forward run id, covered sessions, disposition and failure code — in `intraday_certification_job_item` and mirrored into `intraday_strategy_eligibility.evidence_refs`. Independent operator REVIEW remains separate; certification completion is not trading authorization.

## What remains for owner approval
- Whether to define a profitability/robustness `FAIL` gate (thresholds, risk-adjusted metrics) and its exact values.
- The frozen final-holdout partition and identifier.
- Promotion of `p00-03.v1` from PROVISIONAL to APPROVED.
