# Intraday delivery reconciliation — 30 November 2026

Status vocabulary follows `docs/runbooks/trading-delivery-progress.md`. **VERIFIED** requires an authorized REVIEW receipt on the same revision, dependencies accepted, and actual evidence. Nothing in this document is a VERIFIED claim; no receipt was posted.

## 1. Sources and baseline

- **Registry of record:** `trading_delivery_ticket` / `trading_delivery_dependency`, seeded by `backend/src/main/resources/db/migration/V147__trading_delivery_progress.sql` (93 stable IDs; 50 are `INTRADAY`; 162 dependency edges). V147 seeds **no receipts**. A ticket becomes VERIFIED only from an append-only `REVIEW` receipt written by an operator through `POST /api/operator/trading-delivery/tickets/{ticketId}/evidence`.
- **Notion criteria:** P01-03 (`42736a828cb68152aefdd5d6b2df9f33`) and P01-05 (`42736a828cb6813b84f1ffef80e39576`) were fetched on 30 Nov 2026. Both are `Backlog`, both state "Not yet accepted", and both have all evidence fields `pending`.
- **Repository baseline:** local `dev` was stale; `HEAD`, `origin/dev` and this branch were at `af055ae`.
- **Local toolchain:** Java 21 / Maven ran the unit tests. Docker daemon was not reachable, so Testcontainers integration tests were not run locally. Flutter/Dart SDK is not installed, so no Flutter build or test was run.
- **Not inspected in this pass:** the production database and dashboard, AWS, the deployed host, Angel One credentials, and the owner's Cognito session. The production counts quoted in the brief (5,347 five-minute rows, 513 one-hour rows, 0 failed windows) were used only as reported observations.

## 2. Dashboard state versus the registry

The brief's "0/50 verified" is the expected result of the design. The registry counts only REVIEW-backed receipts. No such receipt exists in the repository, and writing one requires operator credentials that this session does not hold. Missing *verification evidence* and missing *implementation* are different problems. This document records them separately.

## 3. P01-03 — Acquire complete pilot data and needed intervals

**Verdict: IN_PROGRESS (not VERIFIED).** Implementation is largely present and merged. The acceptance criteria are not met.

| Notion acceptance criterion | Finding | Status |
|---|---|---|
| Coverage ledger per instrument/day/interval, exchange calendar and quality reasons; no synthesized candles; eligible snapshot IDs | Merged: `owner_private_intraday_history_window` (V146) records per-window `expected_slots` and `present_slots` from `IndianCashMarketCalendar.expectedSlots` (holiday-aware via `market_holiday`). Stored bars must match expected calendar timestamps, so synthesized or off-calendar bars are rejected (`OwnerPrivateIntradayRepository.saveHistory`, `OwnerPrivateIntradayCollector.collectHistorical`). **Missing:** the ledger is per window, not per instrument/day/interval; quality reasons exist only as `error_code` for failed provider calls; **no eligible-snapshot IDs exist anywhere**; instruments that fail resolution are skipped silently (`continue`) with no recorded exclusion. | PARTIAL |
| Exact-head relevant tests and negative cases pass; attach PR/CI evidence | PR #2140 (merged 2026-11-29, merge `8aa098a013c84842dc5352af4566d07d345b7ac9`, reachable from `origin/dev`), head `05b28b8f76103ad6a8c06c74e5ce2c4a08f54c19`: check `Backend tests with PostgreSQL and Testcontainers` = **success**. Locally: `OwnerPrivateIntradayCollectorTest` 6/6, `OwnerIntradayHistoryPlanTest` 4/4, `OwnerPrivateIntradayControllerTest` 5/5, `IndianCashMarketCalendarTest` 7/7 pass on the tree including this pass's change (see §5). | PARTIAL |
| Runtime/research evidence verified where required; remaining blockers recorded | Reported production counts (5,347 five-minute, 513 one-hour rows) are row counts, not coverage. At 75 five-minute bars and 7 one-hour bars per complete pilot session, 5,347 rows is at most ≈71 complete symbol-sessions and 513 rows at most ≈73. The system does not compute eligible sessions, so the "60+ eligible sessions" target is **not established**. No eligible-snapshot evidence exists. | NOT MET |

Other observations:
- `present` counts only bars with `volume > 0`. A genuine zero-volume slot therefore leaves the window `INCOMPLETE` and it is retried every 12 hours. This is conservative and not documented as a rule.
- The history plan is opt-in through `OWNER_PRIVATE_INTRADAY_HISTORY_FROM/THROUGH`. Production configuration for it was not inspected.
- The rolling collector only collects 14 days of five-minute bars per symbol, which is far below the 250–500 session aim.

## 4. P01-05 — Expose ingestion coverage dashboard

**Verdict: IN_PROGRESS (not VERIFIED).** A real database-backed observation surface exists. The coverage dashboard the ticket describes does not.

| Notion acceptance criterion | Finding | Status |
|---|---|---|
| API/UI counts reconcile to PostgreSQL; restart resumes; no hardcoded percentages | `TradingDeliveryObservationService.capture` reads counts directly from PostgreSQL (`owner_private_intraday_history_window` by status; `owner_private_intraday_candle` by interval) and writes them atomically to `trading_delivery_observation`. Restart resumes because claims and windows are durable. The Flutter page (`apps/trading_client/lib/src/features/trading_delivery/trading_delivery_progress_page.dart`) renders counts and states with no percentage. `TradingDeliveryProgressIT` checks exact equality for one metric (`HISTORY_WINDOWS_SUCCEEDED`, seeded row) against SQL; the other metrics are not reconciled by any test. | PARTIAL |
| Requested vs complete symbol/session/interval, checkpoint, failures and cooldowns; partial vs eligible; real counters | **Not implemented.** The observation surface shows only aggregate window counts by status (RUNNING/SUCCEEDED/INCOMPLETE/FAILED) and total candle rows per interval. It has no per-symbol or per-session breakdown, no requested-versus-complete comparison, no cooldown display, no failure reason, and no partial-versus-eligible split. | GAP |
| Other UI | The only history UI, `historical_data_monitor_page.dart`, reads a host-exported JSON snapshot (`/run/minttick-owner-history/progress.json`) of daily 21-year metadata. It is not PostgreSQL-backed and not intraday coverage, so it is not P01-05 evidence. | NOT P01-05 |

**Defect found and fixed in this pass (see §5):** the owner-only intraday archive API (`GET /api/customer/owner-history/v1/intraday-candles`) read at most 500 rows (`LIMIT 500`) but reported `totalItems = rows.size()` and `hasNext = false`. A five-minute request spanning more than about six sessions therefore returned the earliest 500 bars as if they were the whole range. The Flutter client parses `hasNext` but never acted on it, so the chart presented truncated data as complete. That contradicts the ticket's "API/UI counts reconcile" criterion.

## 5. Change in this pass

The fix is proper cursor pagination, not a size cap.

`OwnerPrivateIntradayRepository.java`:
- `candles(...)` now takes an exclusive `after` cursor and a page size and returns a `CandleSlice(items, hasNext)`. `candle_time` is unique per owner/token/interval series (primary key), so it is a stable, deterministic cursor with no gaps or duplicates across pages. The read uses `LIMIT pageSize+1` to detect a further page without a trailing empty fetch.
- `countCandles(...)` returns the true row count in the range, the denominator for `totalItems`.

`OwnerPrivateIntradayController.java`:
- `/intraday-candles` accepts an optional `cursor` (ISO-8601 instant, validated to lie within the range) and returns an accurate `totalItems` and `hasNext`. The interim `400` overflow response is removed; a range larger than one page is now fully retrievable through successive cursors.

Flutter `customer_market_repository.dart`:
- The owner-archive fetch now loops pages, forwarding `cursor` = the last candle's `candleTime`, merging into one ascending, de-duplicated series. Bounded to 12 pages (≤6000 rows) to cap requests and memory; if the archive is larger, the merged page keeps `hasNext: true` so the view is marked capped, not complete.

Tests:
- `OwnerPrivateIntradayControllerTest`: 7 tests (first-page total+hasNext, exact-page-size last page, cursor forwarded as exclusive bound, malformed/out-of-range cursor rejected, plus the existing auth/validation cases). All relevant unit tests pass locally (controller 7, collector 6, plan 4, calendar 7).
- `OwnerPrivateIntradayHistoryIT`: added `cursorPaginationReturnsEveryCandleOnceAcrossBoundaries`, validating 499/500/501/1050 rows — exact `countCandles`, every candle once, strict ascending order, and `ceil(total/500)` pages.
- `owner_stock_candle_fallback_test.dart`: added a three-page pagination test asserting the cursor advances and all pages merge.
- Not run locally: the repository SQL runs only against PostgreSQL (Docker unavailable here), and Flutter has no local SDK. `OwnerPrivateIntradayHistoryIT` (Testcontainers) and the Flutter CI workflow must pass on the PR. Unverified until that CI is green.

## 6. Remaining work for P01-03 / P01-05 (not done here)

1. Per-instrument/day/interval coverage read model: requested vs complete vs present, exclusions with reasons, cooldown and checkpoint state, and eligible-session counts with a stable snapshot ID. Needs a backend API, a SQL reconciliation test, and Flutter UI with web, Android and iOS evidence.
2. Record instrument-resolution exclusions explicitly instead of `continue`.
3. Produce real pilot coverage: configure the history plan for ≥60 eligible sessions and capture the coverage snapshot. This needs production configuration and the owner's private runtime, which were not inspected here.
4. Post IN_PROGRESS receipts (CI and DATA) with the exact PR/SHA evidence in §3, through the operator endpoint. This pass did not post them; see §7.

## 7. Receipt payloads prepared (NOT posted)

Each payload needs an operator credential, a fresh `receiptKey`, and `expectedSequence` equal to the latest receipt sequence (0 for backlog). PR #2140's merge is already on `dev`, so this receipt does not need to wait for §5. It is still an operator action, not an agent action.

```json
{"receiptKey":"<new UUID>","expectedSequence":0,"definitionVersion":1,"state":"IN_PROGRESS","receiptKind":"CI",
 "evidenceRef":"https://github.com/operationReact/AiTradingSystem/pull/2140","revision":"8aa098a013c84842dc5352af4566d07d345b7ac9",
 "reasonCode":"CI_GREEN_PARTIAL_ACCEPTANCE"}
```

PR #2140's CI does not cover P01-05. P01-05 should receive no receipt beyond IN_PROGRESS until the GAP in §4 is closed.

## 8. Intraday ticket inventory (50)

Registry titles and dependencies are copied from V147 by a parser, not retyped. "Reconciled" marks tickets examined in this pass; all others are **not reconciled** and carry no status claim.

| Ticket | Reconciled this pass |
|---|---|
| P01-03 | IN_PROGRESS (§3) |
| P01-05 | IN_PROGRESS (§4) |
| P03-01 … P03-06 | Implementation identifiers exist in backend source: dedicated classes for OPENING_RANGE_BREAKOUT, VWAP_MOMENTUM, MA_RECLAIM, VOLUME_BREAKOUT and RSI_REVERSAL; `SMA_TREND_VOLUME_V1` is a versioned constant in `SmaBacktestEngine`. This shows implementation presence only. Certification evidence is not reconciled. |
| all others | Not reconciled |

| # | Ticket | Phase | Title (registry) | Depends on |
|---|---|---|---|---|
| 1 | P00-01 | P00 Baseline | Reconcile repository, deployment and existing evidence | — |
| 2 | P00-02 | P00 Baseline | Freeze full intraday strategy catalogue | P00-01 |
| 3 | P00-03 | P00 Baseline | Freeze certification protocol and risk criteria | P00-02 |
| 4 | P01-01 | P01 Data | Diagnose missing closing candles and provider permissions | P00-01 |
| 5 | P01-02 | P01 Data | Complete resumable collector runtime and rights checks | P01-01 |
| 6 | P01-03 | P01 Data | Acquire complete pilot data and needed intervals | P01-02 |
| 7 | P01-04 | P01 Data | Build dataset freeze and quality validation | P01-03 |
| 8 | P01-05 | P01 Data | Expose ingestion coverage dashboard | P01-02 |
| 9 | P02-01 | P02 Certification machine | Complete common replay and strategy dispatch | P00-02 |
| 10 | P02-02 | P02 Certification machine | Validate causal fill engine and costs | P02-01, P00-03 |
| 11 | P02-03 | P02 Certification machine | Implement certification job orchestration | P02-01, P01-04 |
| 12 | P02-04 | P02 Certification machine | Implement independent validation and holdout pipeline | P02-02, P02-03 |
| 13 | P02-05 | P02 Certification machine | Persist first genuine evaluation | P01-04, P02-02, P02-03 |
| 14 | P02-06 | P02 Certification machine | Implement evidence and eligibility registry | P02-04, P02-05 |
| 15 | P03-01 | P03 Price strategies | Certify SMA_TREND_VOLUME_V1 | P02-06 |
| 16 | P03-02 | P03 Price strategies | Certify OPENING_RANGE_BREAKOUT_V1 | P02-06 |
| 17 | P03-03 | P03 Price strategies | Certify VWAP_MOMENTUM_V1 | P02-06 |
| 18 | P03-04 | P03 Price strategies | Certify MA_RECLAIM_V1 | P02-06 |
| 19 | P03-05 | P03 Price strategies | Certify VOLUME_BREAKOUT_V1 | P02-06 |
| 20 | P03-06 | P03 Price strategies | Certify RSI_REVERSAL_V1 | P02-06 |
| 21 | P03-07 | P03 Price strategies | Implement and evaluate remaining intended intraday codes | P00-02, P02-06 |
| 22 | P04-01 | P04 News | Establish genuine point-in-time news dataset | P00-02 |
| 23 | P04-02 | P04 News | Implement NEWS_IMPACT_V1 historical evaluator | P04-01, P02-02 |
| 24 | P04-03 | P04 News | Verify Gemini analysis and news-driven certification | P04-02, P02-06 |
| 25 | P05-01 | P05 Universe | Build dated Nifty 500 membership and exact mappings | P00-02 |
| 26 | P05-02 | P05 Universe | Scale historical ingestion in bounded batches | P01-04, P05-01 |
| 27 | P05-03 | P05 Universe | Run cross-symbol certification and regime stress | P03-01, P03-02, P03-03, P03-04, P03-05, P03-06, P03-07, P04-03, P05-02 |
| 28 | P05-04 | P05 Universe | Publish certification coverage and exclusion matrix | P05-03 |
| 29 | P06-01 | P06 Mind | Wire live/snapshot data and eligibility into Mind | P02-06, P05-04 |
| 30 | P06-02 | P06 Mind | Implement regime selection and candidate ranking | P06-01 |
| 31 | P06-03 | P06 Mind | Integrate news-first and strategy-first Mind decisions | P04-03, P06-02 |
| 32 | P06-04 | P06 Mind | Generate personalized risk-reviewed proposals | P06-03 |
| 33 | P06-05 | P06 Mind | Verify end-to-end Mind decision runtime | P06-04 |
| 34 | P07-01 | P07 PAPER | Validate PAPER cash and order lifecycle | P06-04 |
| 35 | P07-02 | P07 PAPER | Implement PAPER position risk and automatic exits | P07-01 |
| 36 | P07-03 | P07 PAPER | PAPER soak, restart and reconciliation | P07-02, P06-05 |
| 37 | P08-01 | P08 LIVE safety | Verify both brokers and account readiness | P00-01 |
| 38 | P08-02 | P08 LIVE safety | Validate guarded manual LIVE order routing | P08-01 |
| 39 | P08-03 | P08 LIVE safety | Complete broker margin/charges and funds UX contract | P08-01 |
| 40 | P08-04 | P08 LIVE safety | Complete protective exits and order reconciliation | P08-02 |
| 41 | P08-05 | P08 LIVE safety | Complete square-off, loss limits and emergency controls | P08-04 |
| 42 | P08-06 | P08 LIVE safety | Manual LIVE readiness and independent activation gate | P08-01, P08-02, P08-03, P08-04, P08-05, P09-02 |
| 43 | P09-01 | P09 UI | Validate chart, stock picker and data freshness | P00-01 |
| 44 | P09-02 | P09 UI | Complete order ticket and broker screens | P08-02, P08-03, P09-01 |
| 45 | P09-03 | P09 UI | Complete Mind and certification UI | P06-05 |
| 46 | P09-04 | P09 UI | Cross-platform release acceptance | P09-02, P09-03, P07-03 |
| 47 | P10-01 | P10 Release | Guarded production rollout and operational health | P07-03, P09-04, P08-05 |
| 48 | P10-02 | P10 Release | Final acceptance review and release sign-off | P05-04, P06-05, P07-03, P08-06, P10-01 |
| 49 | P11-01 | P11 Recertification | Monitor drift, data quality and certification expiry | P02-06, P10-01 |
| 50 | P11-02 | P11 Recertification | Versioned recertification and incident recovery | P11-01 |

---

# Addendum — batch 2 (coverage ledger, coverage API/UI, pagination)

Date: 30 November 2026. Branch `claude/minttick-intraday-ownership-i2qd6r`, PR #2187.

## A. Owner archive pagination (P01 data path)
Superseded the interim 500-row `400` with deterministic cursor pagination (see §5, now updated). Backend unit tests green locally; repository SQL IT (`cursorPaginationReturnsEveryCandleOnceAcrossBoundaries`, 499/500/501/1050) and the Flutter three-page merge test run in CI.

## B. P01-03 coverage ledger (new)
`IntradayCoverageCalculator` (pure) derives, per instrument/interval/trading session: expected (exchange calendar), actual unique present (archive), missing, duplicate (structurally 0 — PK guarantees it), completeness, anomalous (present > expected), eligibility (exactly complete), interval rollups and a true coverage percentage. `IntradayCoverageService` resolves the target universe from the instrument master, **records unresolved symbols explicitly** instead of skipping them, derives present-per-IST-session counts from the candle table, attaches retry state, recent failed/incomplete windows and freshness, and emits a deterministic `eligibleSnapshotId` (SHA-256 over the coverage inputs). Eligible sessions are counted per instrument from complete sessions — **not from aggregate candle counts**, directly addressing the P01-03 gap in §3.

- Verified locally: `IntradayCoverageCalculatorTest` (4), `IntradayCoverageAssemblyTest` (3) — pure logic, no DB.
- CI-only: `IntradayCoverageIT` exercises the SQL (present grouping, failures, retry) on PostgreSQL.
- Still required for P01-03 acceptance: real pilot ingestion producing ≥60 eligible sessions per required instrument. That needs the owner runtime and provider rights, not inspected here. The ledger now *measures* eligibility honestly; it does not manufacture it.

## C. P01-05 coverage API + UI (new)
`GET /api/customer/owner-history/v1/intraday-coverage` (owner-only, Cognito-subject scoped, read-only) returns the coverage report. Flutter: `IntradayCoverageRepository` + `IntradayCoveragePage` (reached from Settings → Intraday Coverage) render target/resolved, fully/partial/missing, requested/complete/eligible sessions, a coverage bar, per-instrument → per-interval → per-session drilldown, failures, retry state, freshness and the snapshot id. All counts come from PostgreSQL via the API; **no mock data and no host-exported JSON** is used for intraday coverage.

- Verified locally: none (no Flutter SDK). `intraday_coverage_repository_test.dart` (parse + inconsistency rejection) and `flutter analyze` run in CI.
- Deployment note: like the other `owner-history/v1` routes, the new endpoint is **not** in `AccountApiOnlyFilter`, so it is served on the owner deployment, not the account-only public edge. If the owner reaches the app through the account edge, that filter must add `GET /api/customer/owner-history/v1/intraday-coverage` — the same pre-existing condition as `intraday-candles`.

## D. Honest status after batch 2
- P01-03: IN_PROGRESS. Implementation + coverage ledger present and (logic) tested; eligibility is now measurable. Real ≥60-session pilot data and an operator REVIEW are still required.
- P01-05: IN_PROGRESS. PostgreSQL-backed coverage API + drilldown UI implemented; CI must prove the Flutter build/tests on web, Android and iOS, and an operator REVIEW is still required.

## E. Acceptance queue (requires authorized human operator and/or runtime)

No receipts were posted. Each item below needs an authorized operator through `POST /api/operator/trading-delivery/tickets/{id}/evidence`; this agent does not self-approve or fabricate review evidence.

| Ticket | Evidence to attach | Commit/PR | CI required | Remaining approval/runtime |
|---|---|---|---|---|
| P01-03 | Owner archive history + coverage ledger | PR #2187 (head of branch); impl PR #2140 merged `8aa098a0` | `Backend tests with PostgreSQL and Testcontainers` incl. `OwnerPrivateIntradayHistoryIT`, `IntradayCoverageIT` | Real ≥60 eligible sessions/instrument from owner runtime; operator REVIEW |
| P01-05 | Coverage API + Flutter drilldown | PR #2187 | Backend CI + `Flutter client` (analyze + tests) + 3-platform build/runtime | Three-platform runtime evidence; operator REVIEW |

CI receipt payload template (IN_PROGRESS, posted by operator only after CI is green on the branch head SHA):
```json
{"receiptKey":"<new UUID>","expectedSequence":0,"definitionVersion":1,"state":"IN_PROGRESS","receiptKind":"CI",
 "evidenceRef":"https://github.com/operationReact/AiTradingSystem/pull/2187","revision":"<40-char head SHA of dev after merge>",
 "reasonCode":"CI_GREEN_COVERAGE_LEDGER"}
```
