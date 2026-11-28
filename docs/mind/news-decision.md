# MintTick Mind — News decision (News Analyzer → Mind connection)

Connects analyzed news to MintTick Mind as a deterministic, read-only conclusion for one instrument
at one as-of cutoff, in both PAPER and (advisory) LIVE views. News may surface a stock and a direction
on its own, or inform a stock a strategy already selected. It never changes the deterministic server
risk, authorization, source identity, expiry, freshness/divergence or idempotency gates, and it never
places, sizes, submits, retries or authorizes an order.

## Contract

`mind.news-decision.v1` — `GET /api/customer/mind/v1/news-decision` (ROLE_CUSTOMER, no-store).

Params: `instrumentId` (active broker id), `asOf` (ISO-8601, not future),
`strategyDirection` (optional `-1`/`0`/`1`). Omitting `strategyDirection` asks "does news alone
surface this stock?" (`NEWS_SURFACED_CANDIDATE`); supplying a side asks "how does news inform a stock a
strategy already selected?" (`STRATEGY_SELECTED`).

Response (abridged): `usageMode`, `impact` (MATERIAL/MINOR/NONE), `direction`
(POSITIVE/NEGATIVE/NEUTRAL/UNCERTAIN), `netDirection`, `confidenceBand`/`confidencePercent` with
`confidenceDrivers`, `dataState` (FRESH/AGING/STALE/CONFLICTING/UNCERTAIN/NO_COVERAGE/UNAVAILABLE),
`blackout`, included/excluded/fresh/aging/conflicting counts, `candidateSide` or `strategyAlignment`,
`paper` and `live` conclusions (each with `authorizesOrder=false`), `evidence[]`, `limitations[]`.

## How the conclusion is derived

`MindNewsDecisionEngine.decide(NewsContext, strategyDirection, liveAvailable)` is pure and
deterministic. It reads only the already-persisted, rights-checked `NewsContext`
(`news.context.v1`): no new model call, no invented facts.

- **Direction** mirrors the as-of aggregate, but is forced to `UNCERTAIN` during an event blackout or
  when the lookup is unavailable.
- **Impact** is NONE with no included evidence, MATERIAL with a trusted direction, else MINOR.
- **Confidence** starts from the mean analyst confidence of the included items (or the aggregate
  uncertainty when none is attached) and is reduced for HIGH/MEDIUM uncertainty, neutral/uncertain
  direction, blackout, a single source, mostly-aging evidence, and conflicting items. Every applied
  factor is listed in `confidenceDrivers`. It is confidence in the evidence, not a probability of
  profit.
- **dataState** is the single "new / aging / stale / conflicting / too uncertain / no coverage /
  unavailable" headline.
- **Strategy alignment** (strategy mode): AGREES/CONFLICTS by the sign of the net direction vs the
  strategy side; NEUTRAL or INSUFFICIENT_EVIDENCE otherwise.
- **Candidate side** (news-alone mode): LONG/SHORT only when impact is MATERIAL and direction is
  trusted; otherwise NONE.

LIVE conclusions are advisory and off unless `app.mind.news-decision.live-conclusions.enabled=true`;
they never authorize capital regardless.

## Code

- `backend/.../mind/news/MindNewsDecision.java` — response contract.
- `backend/.../mind/news/MindNewsDecisionEngine.java` — pure engine.
- `backend/.../mind/news/MindNewsDecisionService.java` — resolves the instrument symbol and the
  as-of `NewsContext`, fails closed to UNAVAILABLE on an unknown instrument or a lookup failure.
- `backend/.../api/CustomerMindNewsDecisionController.java` — customer endpoint.
- `apps/trading_client/.../data/mind_news_decision_repository.dart` — client model + validation
  (rejects any payload that claims it can authorize an order).
- `apps/trading_client/.../presentation/mind_news_decision_panel.dart` — the surface. A mode selector
  (News alone / If strategy is long / If strategy is short) drives both usage modes; it renders the
  headline, impact/direction/confidence, data-state banner, PAPER and LIVE conclusions, and the
  supporting evidence.
- Surfaced from the Mind decision-history panel ("Mind news decision") for any recorded candidate
  with a retained instrument id, using that candidate's data cutoff as the as-of.

## Verification

- `MindNewsDecisionEngineTest` (13) and `MindNewsDecisionServiceTest` (3) pass: `mvn -Dtest`
  run under `backend/` (JDK 21, Maven). They cover both modes, the freshness/conflict state machine,
  blackout and unavailable fail-closed paths, strategy-direction normalization, and assert that no
  conclusion ever authorizes an order.
- Dart tests added (`test/mind_news_decision_repository_test.dart`,
  `test/mind_news_decision_panel_test.dart`) but **not executed here**: no Dart/Flutter SDK is present
  in this environment, so web/Android/iOS runtime acceptance is UNVERIFIED (consistent with
  `docs/FLUTTER_CORRECTION_AUDIT.md`). Run `flutter test` where the SDK exists.

## Known next increment (honest gap)

The News Analyzer article feed is symbol-based and the customer app has no customer-scoped
symbol→instrument-id resolver, so the decision currently opens from contexts that already carry an
instrument id (Mind decision history). Opening it directly from a headline needs a customer endpoint
that resolves an analyzed article's impacted symbol to an active instrument id. It is deliberately not
half-built here.
