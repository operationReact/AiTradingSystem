# FLATTRADE Pi V2 — owner-only integration

Official contract: https://pi.flattrade.in/docs (V2, 31 March 2026).
Current eligibility and undertaking: https://flattrade.in/algo-terms/.
This initial commit adds an isolated Java account-read transport and contract fixtures only. It does not enable any orders or expose a customer route.

## Remaining acceptance gates

- Confirm owner eligibility and approved Pi V2 key, expected UCC, registered backend egress IPv4, and exact production callback URL. No secrets in source, mobile app, or logs.
- Wire owner-only backend service using server-side secure configuration, official browser login, verified UCC, single-use short-lived request handling and conservative expiry before 05:00 IST. Do not assume FLATTRADE echoes OAuth state; design and verify an authenticated completion flow or provider-supported state before allowing a public callback. Validate status against broker, clear expired session, and implement disconnect. No cross-customer sharing.
- Add explicit account-only API, edge routes, API security tests, and audit metadata; no raw token in response. Map only documented account data; distinguish unavailable, empty, and rejected.
- Add third broker card and dashboard in Flutter, independent status/refresh, reconnect, funds/holdings/positions/order history, and separate broker-specific balances. Reconcile portfolio aggregation by instrument without conflating broker balances.
- Verify instrument master and WebSocket V2 protocol; integrate market data only after coverage and entitlement evidence.
- Order execution remains disabled until exchange/broker approval, owner permissions, static IP, limit/stop-limit capability, centralized risk, margin, kill switch, idempotency, reconciliation and paper preflight are independently verified. Do not use real order placement as an integration smoke test.
- Run backend and Flutter CI, review dev PR, promote to main only after passing acceptance; build Android and verify real read-only login on production.

The official token endpoint requires SHA-256 of API key + request code + secret and returns client ID plus token. The account-read endpoint uses PiConnectAPI V2. The official browser flow is required. Daily tokens are cleared 05:00–06:00 IST; reconnect after 06:00.
