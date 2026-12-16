# MM-09 / MM-10 evidence and release acceptance

Roadmap: [Master MintTick Mind v2.0](https://app.notion.com/p/43836a828cb68165ae14c949eed7d0a8?pvs=204).

## Independent evidence populations (MM-09)

The adaptive outcomes read model separates immutable prospective research outcomes from private, recorded simulator executions. It retains cohort/version/protocol, coverage, execution revision/provider, costs and observation cutoffs. Two fixed 30-day windows require complete candidate resolution and at least 30 outcomes in each comparable cohort before a directional review is issued. This is an engineering review threshold, not a statistically certified acceptance policy. No cross-population return comparison, automatic strategy change, promotion, suspension, risk approval or dispatch exists.

Remaining: calibrated forecasts linked to exact executed signals, regime attribution, causal drift and operational incident evidence, precommitted champion/challenger evaluation, measured ML/OSS latency and cost versus a matched simple baseline. No new ML model is justified by an empty execution ledger.

## Existing compute benchmark receipt (MM-10.1)

Source: https://github.com/operationReact/AiTradingSystem/actions/runs/49851758523/job/153612716774
Test: MindFullRosterBenchmarkTest, PR #2570 head 93f495d3941d8e7276fb0975c80b0c567d079d3d.
Observed at 2026-12-16T16:54:39.727Z.

| Measurement | Value |
| --- | --- |
| Synthetic equity roster | 1500 |
| Closed-bar contexts | 3000 |
| Definitions / directions | 75 / 100 |
| Evaluated rules / warming | 300000 / 0 |
| Elapsed | 1489.23 ms |
| Throughput | 2014.47 bars/s |
| P99 compute upper bound | 25 ms |
| P99 queue upper bound | 2000 ms |
| Failed / overloaded | 0 / 0 |
| Heap at observation | 1203345496 bytes |

The same successful CI run reported 4653 tests, zero failures/errors and 11 skipped. This is a prior revision and synthetic compute benchmark, not exact-head acceptance, matched before/after optimization, actual source capacity, broker latency, peak RSS or an AWS sizing measurement.

## Current release acceptance (fail closed)

| ID | Required evidence | Status |
| --- | --- | --- |
| MM-10.1 | Matched baseline and optimized revisions, input fingerprints, identical resource limits, cold/warm, outage/load and live feed coverage | Partial: existing compute receipt only |
| MM-10.2 | Exact-head full CI including Flutter, integration, security, edge, migration, provider/broker and real-data tests | Pending for this revision |
| MM-10.3 | Isolated backup restore drill, rollback and restart receipts, provider quota and queue recovery, protected exits, secrets hygiene and measured costs | Not certified |
| MM-10.4 | Reviewed merge, exact main release, SSM receipt, database/backend/web and authenticated edge/UI verification | Pending |
| MM-10.5 | Accepted evidence mapped to MM tracker, per-category limitations, separate owner LIVE approval | Pending |

Latest directly observed production aggregate (prior MM08 check): Flyway 174; PAPER/MANUAL; zero owner capital approvals; zero automated Mind PAPER trades; 93 existing delivery definitions, zero MM-prefixed definitions. Do not mark previous MM gates accepted from these facts.

## Release order

1. Resolve MM08 exact-head CI and merge only if green; update dependent branch without losing parallel changes.
2. Verify this exact revision's applicable gates; confirm SQL read models in PostgreSQL.
3. Promote exact approved main SHA with existing PAPER SSM release workflow and account API edge update. Do not edit execution flags, approval records or provider rights.
4. Validate deployed schema, health, authenticated owner evidence, zero-data and stale states, and signed APK/web if UI changed.
5. Collect independent matched benchmark and restore evidence; record genuine provider and market-session results only when available. Record failures and skipped tests explicitly.
6. Close individual roadmap acceptance only after required receipts exist. LIVE execution remains a separate owner-authorized decision.

MM08 prerequisite #2571 merged as `a804947bb6eed7de7699f50acb024021381a1680` after five green checks. MM09/MM10 PR now targets main; require its own full exact-head checks.
