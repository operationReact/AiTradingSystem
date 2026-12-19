# Options intraday virtual position management
Stacked on #2676. No LIVE permission/configuration change.

* Existing worker polls every two seconds for the dedicated intraday room; open baskets are evaluated ahead of entries, with one wallet mutation per lease. Price exit uses fresh coherent bid/ask, costs and depth model. Missing data never creates a fill.
* Explicit soft pause blocks new automated buys, basket adjustments and rolls but keeps defensive exits active. Existing hard stop and unknown/audit failure stop remain fail-closed. A manual order is independent.
* A fresh newer closed-bar independent research invalidation (opposite trend for directional setups; breakout for range setups) can exit. No inference from missing data. Existing 15%/8% target/stop on reserved cash and existing trailing/delta/margin rules remain unchanged; these are experimental defaults, not optimized.
* Intraday basket missed at cutoff owing to feed outage is closed on the first eligible next-session check. Existing feed reconnect/watchdog remains; restart initial subscription prioritizes current master-verified open basket legs within existing socket capacity. Excess/unverified contracts and expired contracts require the existing quote/settlement recovery paths.
* Durable latest per-basket check and reason, transition events with owner-scoped endpoint, and compact UI status. Actual fills remain subject to the existing wallet/order reconciliation and cycle receipts. No automatic strategy retuning.
* CI, database tests, web/Android/iOS and actual market-time recovery/fills remain unverified; no production deployment. Full independent strategy selection and market-time latency are not certified. Existing adjustment flag remains unchanged.
