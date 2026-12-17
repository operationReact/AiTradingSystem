# Flattrade FT01 — owner session foundation

Status: IMPLEMENTED IN SOURCE / live broker verification BLOCKED by approval and credentials.

Scope: real Pi V2 token exchange and read transport (no order mutations), in-memory single-instance owner session, hashed single-use launch and browser-cookie challenges, 5-minute pending TTL, 05:00 IST conservative session cutoff, no login during 05:00–06:00 IST, no credential/token persistence or response exposure. Server restart requires login. Enable flag defaults false. No public or authenticated HTTP routes are added in this PR.

Next: owner-gated controller and edge routing with exact paths, secure HttpOnly SameSite=Lax cookie handoff, no query/body logging, fixed callback page; secure SSM-to-backend injection of MINTTICK_FLATTRADE_API_KEY, MINTTICK_FLATTRADE_API_SECRET and MINTTICK_FLATTRADE_CLIENT_ID, enable only after approval. Keep postback optional. Wire Flutter status and reads, test web/Android/iOS. Owner-only self-developed use; no third-party credentials. Verify actual provider status/response shapes and static IP after approval. No automatic PIN/TOTP or live dispatch. Do not merge mock UI as verified functionality.

Sources: https://pi.flattrade.in/docs ; https://github.com/flattrade/pythonAPI/blob/main/token_generator/setup.md ; https://github.com/flattrade/flattrademcp ; https://flattrade.in/algo-terms/
