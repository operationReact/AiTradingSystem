# Intraday coverage defect audit — 30 November 2026

Audit of the 13 potential defects raised for the P01-03/P01-05 coverage implementation (PR #2187, merged to `dev`/`main`). Each verdict is traced to code. Confirmed defects are fixed; non-defects state why.

| # | Potential defect | Verdict | Evidence / fix |
|---|---|---|---|
| 1 | Flutter pagination silently stopping after 12 pages | NOT A DEFECT | `_ownerIntradayArchive` sets `hasNext: true` on the merged page when the 12-page cap is hit, so the view is marked capped, not silently complete. 12×500=6000 ≥ the 65-day 5-min maximum (~4,875). |
| 2 | Concurrent candle ingestion during pagination | NOT A DEFECT | Cursor is exclusive on `candle_time`; candles appended after the cursor appear in later pages, earlier ones already passed. Ingestion only appends forward (completed bars). |
| 3 | Missing/duplicated candles between pages | NOT A DEFECT | Exclusive cursor + archive PK `(owner,exchange,token,interval,candle_time)` make cross-page duplicates impossible; IT `cursorPaginationReturnsEveryCandleOnceAcrossBoundaries` asserts every candle once, ascending, at 499/500/501/1050. |
| 4 | Incorrect expected counts for special sessions | NOT A DEFECT | Expected comes from `IndianCashMarketCalendar.expectedSlots`, which honours `market_holiday` and the Muhurat 2026-11-08 conservative 14:20–15:15 window. Coverage never hardcodes a per-day slot count. |
| 5 | Historical candles outside valid session boundaries | NOT A DEFECT (defence in depth) | Ingestion rejects off-calendar timestamps (`OwnerPrivateIntradayCollector`). If a stray row existed, `present > expected` sets the session `anomalous` and excludes it from eligible. |
| 6 | Incomplete current session marked eligible | NOT A DEFECT | `eligible` requires `present == expected` where expected is the full session; a mid-session day has `present < expected` → not eligible. Controller also defaults `to = today-1`. |
| 7 | Missing instrument mappings | FIXED EARLIER | Unresolved symbols are recorded as `UNRESOLVED` instrument entries (not skipped); asserted by `IntradayCoverageAssemblyTest` and `IntradayCoverageIT`. |
| 8 | Incorrect eligibility across multiple timeframes | NOT A DEFECT | Eligibility is per-interval; an instrument is `fullyCovered` only when eligible sessions ≥ requested across all intervals. Assembly test covers partial (5m short, 1h complete) → `partiallyCovered`. |
| 9 | Snapshot ID unchanged when candle values change | SCOPED TO P01-04 | The `eligibleSnapshotId` is a **coverage** fingerprint over `(date,expected,present)` tuples; it changes when counts change (tested) but not when OHLCV *values* change at constant count. P01-04 (dataset freeze) needs a separate **content** hash over candle values; recorded as P01-04 scope, not a P01-05 defect. |
| 10 | Owner-only API authorization | NOT A DEFECT | `IntradayCoverageController` requires the exact `MINTTICK_ANGEL_ONE_OWNER_SUB` Cognito subject and `ROLE_CUSTOMER`; otherwise 403. Mirrors the other owner-history routes. |
| 11 | Cross-account data isolation | NOT A DEFECT | Every service query is filtered by `owner_subject`; the controller forbids any non-owner subject before the service is called. |
| 12 | Production API gateway routing | KNOWN CONSTRAINT | `api.minttick.com` is the account-only edge (`AccountApiOnlyFilter`; verified: `/actuator/health` 404, `/actuator/health/readiness` 200). Owner-history routes, including `/intraday-coverage`, are not on that filter, so they are served on the owner deployment, not the public edge. Documented; no code change (consistent with existing `intraday-candles`). |
| 13 | DB query performance for large universes | FIXED | Added `MAX_UNIVERSE = 50` cap in `IntradayCoverageService` so a request issues a bounded number of per-instrument queries. Pilot universe is 5. |

## Residual, intentional limitations
- The coverage snapshot fingerprints coverage, not candle content (item 9) — closing that is P01-04 work.
- The coverage endpoint is owner-deployment only (item 12); exposing it on the account edge would require an explicit `AccountApiOnlyFilter` allow-list entry, a deliberate security decision left to the owner.

No ticket is marked complete by this audit. P01-03 and P01-05 remain IN_PROGRESS pending real pilot data and operator review.
