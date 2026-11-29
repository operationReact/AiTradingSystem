# MintTick strategy status — manifest v1 (2026-11-29)

Machine-readable manifest: `docs/strategies/minttick-strategy-manifest.v1.json`
Generator and checker: `scripts/build_strategy_manifest.py` (`--check` fails on staleness). Tests: `scripts/tests/test_strategy_manifest.py` (8 passing).
Catalog source: `docs/mintick-mind/MODELS_AND_STRATEGIES.md` (copied from commit `547d733a9` on `origin/docs/mintick-mind-implementation-blueprint-20261109`, sha256 pinned in the generator).

## 1. Catalog resolution

- The catalog has **232 templates, STR-001..STR-232, 20 families**. Family declared counts sum to 232. This is a design inventory. The Notion master plan states it is not 232 executed strategies.
- **The "142 Swing" figure is now explained.** It equals the number of templates whose family-level "Proto horizons" line contains "Swing". It is a tag count, not a validated eligibility list. It includes non-equity families (Execution & Risk, AI & ML, Market Regime).
- Intraday tag count: **135**. Union of Intraday or Swing: **159**. Overlap: **118**.
- F&O (separate 43-template program): **43**.

## 2. Exact counts (stage ladder, per horizon)

Each template keeps separate readiness per horizon tag. Denominators are family-level tags.

| Horizon | Catalogued (tagged) | Implemented + catalog-mapped | Evaluator verified by audit | Data-ready | Backtested (real data) | PAPER-verified | Deployed to main revision a5e5676 |
|---|---|---|---|---|---|---|---|
| Intraday | 135 | 5 | 0 | 0 | 0 | 0 | 5 (code present; scan output not verified) |
| Swing | 142 | 7 | 0 | 0 | 0 | 0 | 0 (dev-only) |
| F&O (separate) | 43 | 8 | 3 (STR-170/171/172) | 0 | 0 | 0 | not checked |

Overall: 232 catalogued IDs. **21 distinct catalog IDs have an executable mapped implementation.** 23 executable implementations exist in total. Two have no catalog entry and are not counted as catalog implementations: `NEWS_IMPACT_V1` and `SWING_GOLDEN_REGIME_PULLBACK_V1`. Data-ready, backtested and PAPER-verified are **0** everywhere. Each of those is a measured claim, so zero means none has been produced yet, not that they failed.

Mapping grades: EXACT means the names are identical (STR-024 Opening Range Breakout, and the 8 F&O futures classes). NEAR means the mechanics are similar and the spec needs confirmation. The 7 swing and 4 intraday NEAR mappings are proposals.

## 3. Evidence and blockers

- **Data (BLOCKED):** AWS credentials are expired in this session. The `sts:GetCallerIdentity` probe and the AWS run_script tool both rejected them. Coverage, duplicate rate, freshness and adjustment status cannot be measured here. The only proven archive is RELIANCE-EQ ONE_DAY for 4 sessions (23/25/26/27 Nov 2026 IST), as reported by the operator and not re-verified.
- **Backtests (NOT RUN):** the generic cost-aware engine on `dev` has no real-data run, and the fill-at-open volume leakage audit is not done.
- **PAPER (UNVERIFIED):** release run `46237849337` for `main` at `a5e5676` succeeded, including the post-deploy Java/DB/Flutter health check and a Gemini check. Strategy-level candidate, order and fill evidence was not checked.
- **Unmapped templates (211 of 232 IDs have no mapped implementation):** blockers are classified per template in the manifest. The largest groups: OHLCV plus corporate-action validation not available (66), F&O chain/OI rules (35), point-in-time fundamentals (30), quote/order-book depth (15), ML artefact and governance (15), event/news rights (12), execution/risk templates that are controls, not alphas (12).

## 4. Release and branch state (rechecked 2026-11-29)

- `origin/main` head `a5e5676`. `origin/dev` head `13a88c6` (swing, PR #2089).
- **Branches have diverged:** `main` has 54 commits not on `dev` (includes LIVE gate, news, daily backfill, #2119/#2120). `dev` has 133 commits not on `main` (includes swing). Reconciling them is a branch-gate decision for the owner and was not done.
- **Public web (not published):** no `minttick-public-web-deploy` run exists for `a5e5676` or `fbf5d81`. The public site has not been republished from the intraday UI. Merging to main does not do that.
- **Open PRs:** 30, all targeting `dev`. None targets `main`.

## 5. Not done in this pass (honest scope)

- No new strategy evaluators were implemented. The 232-template catalog has 21 mapped implementations.
- No data ingestion, backfill or coverage measurement (AWS blocked).
- No backtest, no PAPER order verification, no LIVE probe.
- No Flutter change. The Mind fixtures still show the 232 count as a design inventory (`mind_system_screens.dart`, `mind_analytics_screens.dart`). Replacing them with manifest-driven data is the next Flutter step.
- No merge to `dev` or `main`, no release, no public web publish.
