# MM-08 evidence and rollout checklist

Authoritative roadmap: [Master MintTick Mind v2.0](https://app.notion.com/p/43836a828cb68165ae14c949eed7d0a8?pvs=204).
The existing PostgreSQL delivery registry is independent of the MM roadmap.
Do not infer MM acceptance from the percentage of P-program tickets.

| Roadmap ID | Engineering evidence in this branch | Acceptance still required |
| --- | --- | --- |
| MM-08.1 | Existing live-processing feed, queue and CPU/memory; new interval rates from same-run server samples | Actual market-session stream and latency evidence |
| MM-08.2 | Intraday registry by asset class, 24-hour persisted observations, exact PAPER contract records, Trendlyne process-local reuse counters | Cross-horizon calibrated ranking and verified product-specific coverage |
| MM-08.3 | Owner-only PAPER runtime evidence, per-room reserved capital and audit receipts in existing Execution/Risk/Audit tabs | Deployed authenticated API, owner-approved policy, real automated PAPER trades |
| MM-08.4 | Counts of real PostgreSQL delivery definitions and MM definitions; explicit unmapped state | Reviewed mapping from Notion MM tasks to registry acceptance receipts; do not seed verified status |
| MM-08.5 | Foreground polling, timeout/empty/error/stale handling, existing live snapshot tests | Exact-head CI, production web/mobile accessibility and signed APK validation |

## Evidence interpretation

- Registry certification/readiness flags are not broker authorization. Exact active PAPER contract records are separate.
- Persisted live research observations are not orders. The 24-hour window uses candle time and excludes future evaluation timestamps.
- Automatic PAPER receipts are separate from manual cycles, backtest results and LIVE orders.
- Trendlyne counters represent process-lifetime reuse and gateway attempts, not billed calls; quota reservations are reported separately by the existing status endpoint.
- API reads are bounded, do not dispatch orders, do not approve capital, do not call a provider, and do not modify the tracker.

## Release verification

1. Check exact PR head for all applicable backend, Flutter, edge, security and image gates.
2. Deploy approved main SHA to existing PAPER host and update existing private account proxy; validate unauthenticated and non-owner rejection.
3. Use authenticated owner session to inspect research/runtime evidence and individual room receipts; verify against PostgreSQL under the same scope.
4. Check unknown, stale, empty, narrow viewport, larger text, foreground/background and manual refresh behavior.
5. Record actual acceptance evidence and update the Notion mapping without manufacturing completion. Never change real-money dispatch or automatically approve a risk policy.
