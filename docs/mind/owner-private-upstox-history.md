# Owner-private Upstox daily history

This path is intentionally separate from the shared Golden Source and
`market_candle` tables. It uses the existing owner Analytics Token, the current
Upstox NSE equity ISIN reference, and the exact active NSE `-EQ` instrument
mapping. Unmapped or ambiguous listings fail closed.

## Scope and controls

- `MINTTICK_UPSTOX_OWNER_PRIVATE_HISTORY_ENABLED` defaults to `false`.
- A request requires a customer JWT whose subject exactly matches the configured
  owner subject. It accepts one active NSE equity and a maximum 3,650-day
  date difference per request (Upstox's documented daily-history decade limit).
- Daily responses are checked by the Upstox parser, mapped to NSE session dates,
  and written only to `owner_private_daily_candle`. A separate window ledger
  records expected/received sessions and sanitized failure codes.
- Owner-level request pacing is enforced in PostgreSQL. The endpoint returns
  coverage metadata, not candle values or provider credentials.
- Incomplete responses remain explicitly incomplete. Existing last-good rows
  are not deleted, no missing session is synthesized, and no rows are copied to
  shared market or Golden Source tables.
- The owner-private backtest dataset can read these daily rows only when the
  exact instrument ID, symbol, token, catalogue version, and configured owner
  all match. Zero-volume or incomplete windows remain ineligible.
- This path does not enable Mind's scheduled roster, model training, customer
  sharing, paper execution, or live order dispatch.

## Activation and acceptance

Enable the feature only in the owner PAPER environment after the application
build and Flyway V161 have passed CI. Acceptance requires a real owner-authenticated
request, a successful exact ISIN resolution, persisted rows in the owner-private
table, correct expected/received coverage, and proof that the same rows are
absent from `market_candle` and the shared Golden Source. A source connectivity
probe alone does not satisfy archive acceptance.

The existing Upstox API Usage Policy permits API users' private analysis and
local data storage for their own use. This implementation keeps that data
owner-scoped and does not expose it to other MintTick accounts.
