# MintTick Mind compact customer workspace

The authenticated Flutter Mind route uses four stable destinations (Today, Trade,
Research, Track) and one settings entry. Product navigation no longer exposes the
historical design gallery or clickable mock preview. Historical reference screens
and their standalone tests remain in the repository.

| Destination | Source / behavior |
| --- | --- |
| Today | Existing customer live-processing snapshot, options intelligence, stored Trendlyne swing ranks, room-scoped options worker states |
| Trade | Existing auto options room/state/history/control APIs, listed F&O discovery, local hypothetical expiry payoff, real virtual rooms, stock scanner and execution qualification |
| Research | Stored Trendlyne trade effects, swing and multibagger evidence; customer news; options market intelligence; strategy/model capability registry; real replay and walk-forward panels |
| Track | Recorded PAPER decisions and journal; journal performance; options strategy analytics and open marks; server virtual portfolio and risk |
| Settings / Advanced | Existing broker preferences, room pause, source readiness, runtime health, Trendlyne verification, ingestion, controls and research-engine registry |

Today polls runtime every 5 seconds, options intelligence every 15 seconds and
stored swing rankings every 60 seconds. No external Trendlyne lookup is added.
The other existing pollers retain their server contracts. Options conditions,
risk and PAPER/LIVE authority are unchanged; the payoff calculator does not
submit orders, assumes explicit user-entered premiums, and excludes fees and
margin.

No verified unified equity-market verdict, FII/DII feed, general event feed,
agent council or calibration service is assumed. Where a source is missing, the
product shows source unavailable instead of mock metrics. Option-specific
regimes and the operator event calendar remain in actual options intelligence.
The option-chain/payoff discovery API is the currently supported listed NSE
contract route; this work does not implement new derivatives execution coverage.

Validation: navigation tests at 320/390/412 dp and expiry-payoff unit test added
or updated. Flutter SDK unavailable to the implementation workspace; analyzer,
widget tests and platform builds (web, Android, iOS) are pending independent CI
and device/runtime verification. No deployment or LIVE activation in this PR.
