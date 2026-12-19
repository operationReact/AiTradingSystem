# Mind independent analysis boundary

Mind's product workspace reads market observation receipts. It does not read account balances, room configuration, fills or broker permissions. Account execution remains in the existing separate execution paths; no dispatch flag changes.

- Equity scanner lifecycle: app.mind.equity-analysis.enabled (default true), source rights and market session still required. Its simulator is a separate optional consumer.
- NIFTY directional option analysis: app.mind.option-analysis.enabled (default true), market-session cycle, separate intraday and positional receipts. Missing data is explicit. No quote selection or order creation.
- GET /api/customer/mind/v1/analysis: owner only, read-only bounded research observation list, status and counts. No profit or fill evidence. The equity receipt table records accepted observations only; historical abstentions cannot be reconstructed.
- Existing stored Trendlyne research remains available. Futures, positional equity and advanced basket-strategy independent receipts are not implemented by this change and are not represented as running.
- Existing execution records and risk policy are unchanged. Compatibility prototype screens and execution-adapter API contracts remain in the repository, but are not reachable via the authenticated Mind product workspace.

Validation: new scheduler isolation cases and Flutter receipt/navigation tests. Full Spring, PostgreSQL and Flutter platform CI required before deployment.
