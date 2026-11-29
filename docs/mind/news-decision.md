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
  run under `backend/` (Maven, offline). They cover both modes, the freshness/conflict state machine,
  blackout and unavailable fail-closed paths, strategy-direction normalization, and assert that no
  conclusion ever authorizes an order.
- Dart tests added (`test/mind_news_decision_repository_test.dart`,
  `test/mind_news_decision_panel_test.dart`) but **not executed here**: no Dart/Flutter SDK is present
  in this environment, so web/Android/iOS runtime acceptance is UNVERIFIED (consistent with
  `docs/FLUTTER_CORRECTION_AUDIT.md`). Run `flutter test` where the SDK exists.

## News-first flow (article to Mind assessment)

The News Analyzer's article detail offers "Ask Mind about affected stocks". It opens the Mind
assessment for that one article:

1. `GET /api/customer/mind/v1/news-articles/{articleId}/resolution` (`mind.news-article-resolution.v1`).
   The article must pass the DISPLAY rights clause, or the endpoint returns 404 and discloses nothing.
   It returns the article's timing (published, received, analyzed, valid until, inside the window at the
   resolution instant) and, for each analyzer-named symbol, a status:
   - `RESOLVED`: exactly one active NSE cash-equity instrument has base symbol `BASE-EQ`.
   - `AMBIGUOUS`: more than one match. Mind never chooses one.
   - `NOT_FOUND`: no match. Indices and non-cash names land here.
   - `INVALID_SYMBOL`: the name is not a valid ticker shape.
   Symbols from an analysis that did not complete are not resolved.
2. For each `RESOLVED` symbol, the client calls the existing `news-decision` endpoint at the resolution's
   `asOf`, so the assessment is evaluated at one consistent cutoff.

The resolver is `MindNewsArticleResolutionService` (`mind/news/`), backed by
`InstrumentMasterService.activeNseCashEquitiesByBaseSymbol` (active catalogue only). It reports up to
three matches so that "several" is distinguishable from "one", and it never picks a row.

Client: `MindArticleAssessmentPage` shows the article, its timing, and each symbol's status. Each
`RESOLVED` symbol embeds `MindNewsDecisionPanel`, which offers the same news-alone and strategy-side modes.

Limits, stated in the response:
- The resolution uses the current active catalogue, not a historical listing. Point-in-time issuer
  proof is the separate verified-news evidence endpoint.
- Only NSE cash equities are resolved. BSE-only names are reported as NOT_FOUND.

## Verification status

- Backend: `MindNewsArticleResolutionServiceTest` (7), plus the engine and service tests above, pass under
  Maven offline. See the run record in the final report.
- Flutter: the client pins Flutter 3.47.0 stable (as in `.github/workflows/flutter-client.yml`). It was
  installed in this environment, and `flutter analyze` reports no issues. `flutter test` runs the Mind
  decision, article-assessment and related suites; see the run record for the pass count.
- Not verified here: Android build/runtime and iOS build/runtime. This environment has no Android SDK, and
  iOS tooling requires macOS. Web runtime was not exercised in a browser. These remain UNVERIFIED/BLOCKED
  under `docs/FLUTTER_CORRECTION_AUDIT.md`.
- Not covered: the Market Intelligence page's article sheet. Only the Mind News Analyzer article detail is
  wired to the assessment in this change.
