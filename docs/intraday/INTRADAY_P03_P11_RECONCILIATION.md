# Intraday P03–P11 reconciliation — 30 November 2026

Code-traced, responsibility-level reconciliation of the remaining phases, completing detailed reconciliation of all 50 Intraday tickets (P00–P02 and P08 are in their own docs). Source/test existence is recorded as evidence, never as certification or readiness. Nothing here is marked verified. Many downstream items are gated on the P00-02 denominator approval and the P00-03 frozen protocol.

## P03 Price strategies (P03-01…07)
- Evidence: six deterministic evaluators exist and dispatch via `StrategyRegistry` (`OpeningRangeBreakoutStrategy`, `VwapMomentumStrategy`, `MovingAverageReclaimStrategy`, `VolumeBreakoutStrategy`, `RsiReversalStrategy`, SMA via `SmaBacktestEngine`); OOS/walk-forward evaluators (`MindOrbOutOfSampleEvaluator`, `MindOrbWalkForwardService`, `MindMaWalkForwardEvaluator`) and tests exist.
- P03-01…06: IN_PROGRESS — evaluators + replay/OOS machinery present; a per-strategy **certified disposition** is absent (depends on P02-06 registry + real pilot data).
- P03-07 (all remaining frozen codes): GAP — 97 strategies are catalogue-only; cannot be scoped until P00-02 freezes the intraday denominator.

## P04 News (P04-01…03)
- Evidence: extensive news stack — `NewsIngestionJob`, `NewsAnalysisService`, `GeminiNewsAnalysisProvider`, `NewsAiEvidence*`, point-in-time/leakage tests (`NewsLeakageAuditTest`, `NewsFeaturePolicyTest`, `NewsShadowEvaluatorTest`, `NewsBacktestAnnotatorIT`), Gemini smoke.
- P04-01 (point-in-time dataset): IN_PROGRESS (strong) — provenance/leakage controls tested; authorized immutable issuer identity needs confirmation.
- P04-02 (NEWS_IMPACT evaluator): IN_PROGRESS — evaluator + annotation present.
- P04-03 (Gemini receipts + news OOS): IN_PROGRESS — Gemini receipts exist; independent news OOS disposition depends on P02-06.

## P05 Universe (P05-01…04)
- Evidence: `IndexConstituentCsv`, `MarketUniverseMembershipStore`, `OfficialMarketSourceIngestionService`, `OfficialCashEquityUniverseIT`.
- P05-01 (dated Nifty 500 membership): IN_PROGRESS — membership store + constituents present; dated/no-survivorship provenance needs confirmation.
- P05-02 (scale ingestion): GAP/BLOCKED — bounded real acquisition depends on P01-04 freeze and real broker/runtime.
- P05-03/04 (cross-symbol certification + coverage matrix): GAP — depend on P02-06 and real data.

## P06 Mind (P06-01…05)
- Evidence: very extensive Mind runtime — `MindReadinessService`, `MindDecisionHistoryService`, `MindDecisionOutcomeService`, prospective signal/outcome/cohort services, `MindPaperCycleService`, news integration, with ITs (`MindPaperCycleServiceIT`, `MindNewsContextIT`).
- P06-01 (live/snapshot + eligibility gate): IN_PROGRESS — readiness + snapshot present; **fail-closed certification eligibility depends on P02-06** (currently NOT_CONNECTED).
- P06-02…05 (regime/ranking, news-first + strategy-first, risk-reviewed proposals, end-to-end runtime): IN_PROGRESS — decision runtime and persisted evidence exist; certification-gated behaviour and real-data end-to-end remain.

## P07 PAPER (P07-01…03)
- Evidence: full paper engine — `PaperExecutionEngine`, `PaperOrderService`, `PaperFillRepository`, `PositionAccountingService`, `PaperReconciliationService`, `TrailingProtectionPolicy`, `IntradayPaperCloseScheduler`, `AutomatedPaperOrder/PositionMonitor`, with many ITs (`ConnectedAutomatedPaperLifecycleIT`, `PaperReconciliationServiceIT`, `IntradayPaperCloseServiceIT`, `PaperRiskV2IT`, `Phase6RestartPersistenceIT`).
- P07-01 (cash + order lifecycle): IN_PROGRESS (strong) — reconciled ledger/positions tested.
- P07-02 (protective exits + auto exits + square-off): IN_PROGRESS (strong) — trailing protection + intraday auto-close + loss handling tested.
- P07-03 (multi-session soak + reconciliation): GAP — needs a prospective multi-session PAPER soak run (runtime), not just unit/IT coverage.

## P09 UI (P09-01…04)
- Evidence: many Flutter screens — `minttick_interactive_candle_chart`, `minttick_room_order_sheet`, `minttick_room_live_order_ticket`, broker hub/reconnect, portfolio, `minttick_customer_states`.
- P09-01 (chart/picker/freshness): IN_PROGRESS — screens exist; three-platform runtime evidence + exact-venue/no-fake-price checks pending.
- P09-02 (order ticket + broker screens): IN_PROGRESS — both-broker tickets exist; funds/readiness parity + platform evidence pending (ties to P08-03).
- P09-03 (Mind + certification UI): GAP/IN_PROGRESS — Mind screens exist; certification UI depends on P02-06.
- P09-04 (cross-platform release acceptance + signed Android): GAP — needs web/Android/iOS runtime + signed install evidence (CI `phase11-android-apk`, `minttick-main-android-apk`).

## P10 Release (P10-01…02)
- Evidence: release workflows (`minttick-main-android-apk`, `minttick-main-oidc-readiness`, `minttick-direct-apk-release`), health endpoints (production readiness UP).
- P10-01 (guarded rollout + operational health): GAP — exact main release SHA + migrations + alerts + rollback evidence not captured as a receipt; production deploy held pending owner go.
- P10-02 (final acceptance + sign-off): GAP — depends on all gates + operator sign-off.

## P11 Recertification (P11-01…02)
- Evidence: delivery ledger supports prerequisite-reacceptance invalidation (runbook); risk `EmergencyStopRule`.
- P11-01 (drift/quality/expiry monitoring, fail-closed invalidation): GAP — strategy-certification drift/expiry monitoring depends on P02-06.
- P11-02 (versioned recertification + incident recovery): GAP — depends on P11-01.

## Portfolio view
- Strongest, test-backed phases: P07 PAPER, P04 News, P02-02/04 mechanics, P08 LIVE-safety reconciliation path.
- Hard gates blocking most certification: **P00-02 denominator (owner approval)**, **P00-03 frozen protocol**, and **P02-06 eligibility registry** (NOT_CONNECTED). Until these exist, P03/P05/P06/P11 certification cannot be completed and no strategy can be VERIFIED.
- Runtime-gated: P05-02 ingestion scale, P07-03 soak, P09-04 three-platform acceptance, P10 release — need owner runtime, broker auth, devices, AWS.
- No ticket is verified; all require operator REVIEW receipts.
