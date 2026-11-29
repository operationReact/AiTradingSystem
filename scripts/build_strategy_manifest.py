#!/usr/bin/env python3
"""Build and verify the MintTick strategy manifest (intraday / swing / F&O).

Sources:
  * docs/mintick-mind/MODELS_AND_STRATEGIES.md  (232 templates, STR-001..STR-232,
    20 families; copied verbatim from commit 547d733a9 on
    origin/docs/mintick-mind-implementation-blueprint-20261109; sha256 pinned below)
  * IMPLEMENTATIONS below: executable Java evaluators, each checked to exist in the repo.

Output: docs/strategies/minttick-strategy-manifest.v1.json

Honesty rules encoded here:
  * A catalog template is never marked implemented unless an executable class is mapped to it.
    Mapping grade EXACT = same name; NEAR = same mechanics, needs spec confirmation;
    UNMAPPED = executable class with no catalog entry (never invented IDs).
  * Horizon tags come from family-level "Proto horizons" lines; they are tags, not validated
    per-template eligibility.
  * Data-ready, backtested and PAPER-verified are FALSE everywhere in v1 because no real-data
    run was performed in this build. The blocker is recorded per entry.

Usage:
  python3 scripts/build_strategy_manifest.py          # regenerate manifest
  python3 scripts/build_strategy_manifest.py --check  # fail if manifest is stale or inconsistent
"""
from __future__ import annotations

import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CATALOG_MD = ROOT / "docs/mintick-mind/MODELS_AND_STRATEGIES.md"
CATALOG_SHA256 = "0c02c08ead94e419132b708f91c0ff8b80a2fdc8ea7e0ea783cf417917641129"
OUT = ROOT / "docs/strategies/minttick-strategy-manifest.v1.json"
SCHEMA = "minttick.strategy-manifest.v1"
TOTAL_TEMPLATES = 232
SCANNER = "backend/src/main/java/in/aitradingsystem/scanner"
TRADINGROOMS = "backend/src/main/java/in/aitradingsystem/tradingrooms"

# Executable implementations present in the repo (verified against source paths at build time).
# evaluator_verified: True only where an existing audit document says a research evaluator is verified.
IMPLEMENTATIONS = [
    # Intraday (scanner, TradingStyle.INTRADAY), present on origin/main at a5e5676 (PAPER release 46237849337)
    dict(code="OPENING_RANGE_BREAKOUT_V1", name="Opening Range Breakout", horizon="INTRADAY",
         source=f"{SCANNER}/OpeningRangeBreakoutStrategy.java", catalog_id="STR-024", mapping="EXACT", evaluator_verified=False),
    dict(code="VWAP_MOMENTUM_V1", name="VWAP Momentum", horizon="INTRADAY",
         source=f"{SCANNER}/VwapMomentumStrategy.java", catalog_id="STR-069", mapping="NEAR", evaluator_verified=False),
    dict(code="VOLUME_BREAKOUT_V1", name="Volume Breakout", horizon="INTRADAY",
         source=f"{SCANNER}/VolumeBreakoutStrategy.java", catalog_id="STR-063", mapping="NEAR", evaluator_verified=False),
    dict(code="RSI_REVERSAL_V1", name="RSI Reversal", horizon="INTRADAY",
         source=f"{SCANNER}/RsiReversalStrategy.java", catalog_id="STR-036", mapping="NEAR", evaluator_verified=False),
    dict(code="MA_RECLAIM_V1", name="Moving Average Reclaim", horizon="INTRADAY",
         source=f"{SCANNER}/MovingAverageReclaimStrategy.java", catalog_id="STR-045", mapping="NEAR", evaluator_verified=False),
    dict(code="NEWS_IMPACT_V1", name="News Impact (news-driven research scan)", horizon="UNCLASSIFIED",
         source="backend/src/main/java/in/aitradingsystem/scanner/NewsDrivenResearchScanService.java",
         catalog_id=None, mapping="UNMAPPED", evaluator_verified=False),
    # Batch-1/2 daily rule evaluators (PROPOSED spec from catalog name; merged to dev via #2124, #2126)
    dict(code="SWING_RSI_MOMENTUM_V1", name="RSI(14) Momentum Cross (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingRsiMomentumStrategy.java", catalog_id="STR-013", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_SUPERTREND_FLIP_V1", name="Supertrend(10,3) Bullish Flip (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingSupertrendFlipStrategy.java", catalog_id="STR-003", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_ADX_DI_CROSS_V1", name="ADX(14) +DI/-DI Cross (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingAdxDiCrossStrategy.java", catalog_id="STR-004", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_STOCHASTIC_MOMENTUM_V1", name="Stochastic(14,3) Momentum Cross (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingStochasticMomentumStrategy.java", catalog_id="STR-018", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_CMF_ZERO_CROSS_V1", name="Chaikin Money Flow(20) Zero Cross (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingCmfZeroCrossStrategy.java", catalog_id="STR-066", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_MFI_RECLAIM_V1", name="Money Flow Index(14) Reclaim of 20 (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingMfiReclaimStrategy.java", catalog_id="STR-067", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_KELTNER_LOWER_RECLAIM_V1", name="Keltner(20,2) Lower-Band Reclaim (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingKeltnerLowerReclaimStrategy.java", catalog_id="STR-041", mapping="SPEC_PROPOSED", evaluator_verified=False),
    # Batch-3 daily rule evaluators (SPEC_PROPOSED; PR #2129)
    dict(code="SWING_EMA_CROSS_V1", name="EMA(20)/EMA(50) Golden Cross (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingEmaCrossStrategy.java", catalog_id="STR-002", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_52W_HIGH_BREAKOUT_V1", name="52-Week High Breakout (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingWeekHigh52BreakoutStrategy.java", catalog_id="STR-026", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_ICHIMOKU_CLOUD_BREAKOUT_V1", name="Ichimoku Cloud Breakout (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingIchimokuCloudBreakoutStrategy.java", catalog_id="STR-006", mapping="SPEC_PROPOSED", evaluator_verified=False),
    dict(code="SWING_PSAR_FLIP_V1", name="Parabolic SAR Bullish Flip (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingParabolicSarFlipStrategy.java", catalog_id="STR-007", mapping="SPEC_PROPOSED", evaluator_verified=False),
    # Legacy daily (pre-existing SMA engine); not part of the swing family
    dict(code="SMA_TREND_VOLUME_V1", name="SMA Trend Volume (legacy daily)", horizon="DAILY_LEGACY",
         source="backend/src/main/java/in/aitradingsystem/backtest/SmaBacktestEngine.java",
         catalog_id="STR-001", mapping="NEAR", evaluator_verified=False),
    # Swing (TradingStyle.SWING), present on origin/dev only (PR #2089 squash 13a88c6)
    dict(code="SWING_DONCHIAN_BREAKOUT_V1", name="Donchian 20-Day Breakout (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingDonchianBreakoutStrategy.java", catalog_id="STR-025", mapping="NEAR", evaluator_verified=False),
    dict(code="SWING_EMA_PULLBACK_V1", name="20/50 EMA Pullback (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingEmaPullbackStrategy.java", catalog_id="STR-010", mapping="NEAR", evaluator_verified=False),
    dict(code="SWING_RSI2_MEANREV_V1", name="RSI(2) Mean Reversion in Uptrend (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingRsi2MeanReversionStrategy.java", catalog_id="STR-044", mapping="NEAR", evaluator_verified=False),
    dict(code="SWING_MACD_CROSS_V1", name="MACD Bullish Zero-Line Cross (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingMacdCrossStrategy.java", catalog_id="STR-016", mapping="NEAR", evaluator_verified=False),
    dict(code="SWING_BOLLINGER_REVERSION_V1", name="Bollinger Lower-Band Reversion (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingBollingerReversionStrategy.java", catalog_id="STR-038", mapping="NEAR", evaluator_verified=False),
    dict(code="SWING_NEW_HIGH_VOLUME_V1", name="60-Day High + Volume Expansion (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingNewHighVolumeStrategy.java", catalog_id="STR-035", mapping="NEAR", evaluator_verified=False),
    dict(code="SWING_GOLDEN_REGIME_PULLBACK_V1", name="Golden-Cross 50-SMA Pullback (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingGoldenRegimePullbackStrategy.java", catalog_id=None, mapping="UNMAPPED", evaluator_verified=False),
    dict(code="SWING_ATR_TREND_V1", name="ATR-Stop Trend Continuation (Swing)", horizon="SWING",
         source=f"{SCANNER}/SwingAtrTrendStrategy.java", catalog_id="STR-075", mapping="NEAR", evaluator_verified=False),
    # F&O futures classes (separate 43-template program). Evaluator verification only where audit says so.
    dict(code="FNO_FUTURES_BASIS_CARRY_V1", name="Futures Basis Carry", horizon="F&O",
         source=f"{TRADINGROOMS}/FnoFuturesBasisCarryV1.java", catalog_id="STR-170", mapping="EXACT", evaluator_verified=True),
    dict(code="FNO_FUTURES_CALENDAR_SPREAD_V1", name="Futures Calendar Spread", horizon="F&O",
         source=f"{TRADINGROOMS}/FnoFuturesCalendarSpreadV1.java", catalog_id="STR-171", mapping="EXACT", evaluator_verified=True),
    dict(code="FNO_FUTURES_ROLLOVER_SIGNAL_V1", name="Rollover Signal", horizon="F&O",
         source=f"{TRADINGROOMS}/FnoFuturesRolloverSignalV1.java", catalog_id="STR-172", mapping="EXACT", evaluator_verified=True),
    dict(code="FNO_FUTURES_OPEN_INTEREST_TREND_V1", name="Open Interest Trend", horizon="F&O",
         source=f"{TRADINGROOMS}/FnoFuturesOpenInterestTrendV1.java", catalog_id="STR-173", mapping="EXACT", evaluator_verified=False),
    dict(code="FNO_FUTURES_PRICE_OI_DIVERGENCE_V1", name="Price OI Divergence", horizon="F&O",
         source=f"{TRADINGROOMS}/FnoFuturesPriceOiDivergenceV1.java", catalog_id="STR-174", mapping="EXACT", evaluator_verified=False),
    dict(code="FNO_FUTURES_MOMENTUM_V1", name="Futures Momentum", horizon="F&O",
         source=f"{TRADINGROOMS}/FnoFuturesMomentumV1.java", catalog_id="STR-176", mapping="EXACT", evaluator_verified=False),
    dict(code="FNO_FUTURES_MEAN_REVERSION_V1", name="Futures Mean Reversion", horizon="F&O",
         source=f"{TRADINGROOMS}/FnoFuturesMeanReversionV1.java", catalog_id="STR-177", mapping="EXACT", evaluator_verified=False),
    dict(code="FNO_FUTURES_HEDGE_OVERLAY_V1", name="Futures Hedge Overlay", horizon="F&O",
         source=f"{TRADINGROOMS}/FnoFuturesHedgeOverlayV1.java", catalog_id="STR-178", mapping="EXACT", evaluator_verified=False),
]

# Repo paths that prove deployment to the PAPER host (origin/main a5e5676, release run 46237849337 success).
MAIN_REVISION = "a5e5676"
MAIN_RELEASE_RUN = "https://github.com/operationReact/AiTradingSystem/actions/runs/46237849337"
DEPLOYED_HORIZON_CODES_ON_MAIN = {"OPENING_RANGE_BREAKOUT_V1", "VWAP_MOMENTUM_V1", "VOLUME_BREAKOUT_V1",
                                  "RSI_REVERSAL_V1", "MA_RECLAIM_V1", "SMA_TREND_VOLUME_V1"}

GLOBAL_DATA_BLOCKER = (
    "AWS credentials expired in this session (sts GetCallerIdentity and run_script rejected); "
    "canonical market_candle coverage cannot be measured. Only proven archive: RELIANCE-EQ ONE_DAY, "
    "4 sessions (23/25/26/27 Nov 2026 IST) persisted on PAPER per operator report, not re-verified.")


def parse_catalog(text: str):
    families, rows, fam, horizons = {}, [], None, {}
    for line in text.splitlines():
        m = re.match(r"^### (.+?) \((\d+) strategies\)", line)
        if m:
            fam = m.group(1)
            families[fam] = {"declared": int(m.group(2)), "proto_horizon_line": None}
            continue
        if fam and line.startswith("- Proto horizons:"):
            families[fam]["proto_horizon_line"] = line
            continue
        m = re.match(r"^\| (STR-\d{3}) \| (.+?) \| (.+?) \| (.+?) \|$", line)
        if m and fam:
            rows.append({"id": m.group(1), "name": m.group(2).strip(), "family": fam,
                         "feature_contract": m.group(3).strip(), "gate": m.group(4).strip()})
    return families, rows


def horizon_tags(family_line: str) -> list[str]:
    tags = []
    if "Intraday" in family_line:
        tags.append("INTRADAY")
    if "Swing" in family_line:
        tags.append("SWING")
    if "Delivery" in family_line:
        tags.append("DELIVERY")
    if "Long-Term" in family_line:
        tags.append("LONG_TERM")
    if "F&O" in family_line:
        tags.append("F&O")
    if "Research" in family_line and "F&O" not in family_line:
        tags.append("RESEARCH")
    return tags


def blocker_class(row: dict) -> str:
    fam, fc = row["family"], row["feature_contract"].lower()
    if fam.startswith("Options") or fam == "Futures":
        return "F&O: option chain / futures OI, lot and expiry rules (separate 43-template program)"
    if fam == "Execution & Risk":
        return "Control or policy component, not a standalone alpha; needs a host-strategy contract"
    if fam == "Short Selling":
        return "Borrow eligibility and intraday short-selling policy not defined"
    if fam == "Statistical Arbitrage":
        return "Aligned multi-asset / pair history and basket universe"
    if fam in ("AI & Machine Learning",):
        return "ML artefact, point-in-time dataset, calibration and governance not built"
    if fam in ("Fundamental & Multibagger", "Factor & Portfolio"):
        return "Point-in-time fundamentals / factor data not in canonical store"
    if fam == "Event Driven" or any(k in fc for k in ("event", "earnings", "corporate", "news", "guidance", "buyback", "dividend", "pledge", "management", "order win")):
        return "Event / news / corporate-action source with rights and point-in-time timestamps"
    if fam == "Market Microstructure" or any(k in fc for k in ("book", "spread", "quote", "depth", "liquidity")):
        return "Quote / order-book / depth data not in canonical daily-candle store"
    if fam == "Market Regime & Macro":
        return "Index / macro / cross-asset series not validated"
    return "Validated OHLCV + calendar + corporate-action adjustment (data readiness blocked)"


# Manual alias candidates (same mechanics as an implemented or catalogued entry; confirm before merging IDs).
ALIAS_CANDIDATES = {
    "STR-005": ("STR-016", "MACD Trend vs MACD Signal Crossover: both MACD cross rules; confirm identical trigger"),
    "STR-008": ("STR-025", "Donchian Trend vs Donchian Channel Breakout: confirm whether trend filter defines a distinct rule"),
}

def swing_disposition(row, implemented_ids):
    """Exactly one disposition per Swing-tagged template; used for the swing accounting table."""
    rid = row["id"]
    if rid in implemented_ids:
        return "STANDALONE_EVALUATOR", None
    if row["family"] == "Execution & Risk":
        return "SHARED_CONTROL_PENDING", "Risk/execution control; to be applied as a shared rule across evaluators"
    if rid in ALIAS_CANDIDATES:
        return "ALIAS_CANDIDATE", ALIAS_CANDIDATES[rid][0] + ": " + ALIAS_CANDIDATES[rid][1]
    bc = row["blocker_class"]
    if bc.startswith(("Event", "ML artefact", "Index", "Aligned", "Quote", "Borrow", "Point-in-time", "F&O", "Control")):
        return "BLOCKED_DATA_SOURCE", bc
    return "PENDING_EVALUATOR", "OHLCV-compatible; no evaluator yet (spec derivation required)"


def build() -> dict:
    text = CATALOG_MD.read_text(encoding="utf-8")
    sha = hashlib.sha256(CATALOG_MD.read_bytes()).hexdigest()
    if sha != CATALOG_SHA256:
        raise SystemExit(f"catalog sha256 mismatch: {sha}")
    families, rows = parse_catalog(text)
    if len(rows) != TOTAL_TEMPLATES or len({r["id"] for r in rows}) != TOTAL_TEMPLATES:
        raise SystemExit(f"expected {TOTAL_TEMPLATES} unique templates, got {len(rows)}")
    if sum(f["declared"] for f in families.values()) != TOTAL_TEMPLATES:
        raise SystemExit("family declared counts do not sum to 232")

    fam_of = {r["id"]: r["family"] for r in rows}
    for r in rows:
        r["horizon_tags"] = horizon_tags(families[r["family"]]["proto_horizon_line"])
        r["blocker_class"] = blocker_class(r)

    # Verify every implementation's source exists at origin/dev (manifest base) and check mapping integrity.
    impl_out, seen_ids = [], {}
    for impl in IMPLEMENTATIONS:
        if impl["catalog_id"] is not None and impl["catalog_id"] not in fam_of:
            raise SystemExit(f"{impl['code']} maps to unknown catalog id {impl['catalog_id']}")
        if impl["catalog_id"] is not None:
            seen_ids.setdefault(impl["catalog_id"], []).append(impl["code"])
        present = (ROOT / impl["source"]).is_file()
        impl_out.append({**impl, "source_present_in_checkout": present,
                         "on_main_revision": impl["code"] in DEPLOYED_HORIZON_CODES_ON_MAIN,
                         "catalog_family": fam_of.get(impl["catalog_id"]) if impl["catalog_id"] else None})
    dup = {k: v for k, v in seen_ids.items() if len(v) > 1}
    if dup:
        raise SystemExit(f"catalog IDs mapped by more than one implementation in same horizon: {dup}")

    # Per (template, horizon) readiness: a tag is implemented only by an implementation of that horizon.
    impl_by_key = {(i["catalog_id"], i["horizon"]): i for i in impl_out if i["catalog_id"]}
    templates = []
    for r in rows:
        horizons = {}
        for tag in r["horizon_tags"]:
            impl = impl_by_key.get((r["id"], tag))
            if impl:
                # PAPER verification is never recorded in v1: no runtime scan output was checked for any strategy.
                state = {"stage": "IMPLEMENTED_MAPPED", "catalogued": True, "implemented": True,
                         "implementation_code": impl["code"], "mapping": impl["mapping"],
                         "data_ready": False, "backtested": False, "paper_verified": False,
                         "deployed_on_main_revision": bool(impl["on_main_revision"] and impl["source_present_in_checkout"]),
                         "blocker": "data readiness, real-data backtest and PAPER verification not performed"}
            else:
                state = {"stage": "CATALOGUED", "catalogued": True, "implemented": False,
                         "implementation_code": None, "mapping": None, "data_ready": False,
                         "backtested": False, "paper_verified": False, "deployed_on_main_revision": False,
                         "blocker": r["blocker_class"]}
            horizons[tag] = state
        unmapped_in_family = []
        templates.append({"id": r["id"], "name": r["name"], "family": r["family"],
                          "horizon_tags": r["horizon_tags"], "feature_contract": r["feature_contract"],
                          "gate": r["gate"], "blocker_class": r["blocker_class"], "readiness_by_horizon": horizons})

    unmapped_impl = [i["code"] for i in impl_out if i["catalog_id"] is None]

    implemented_swing = {i["catalog_id"] for i in impl_out if i["horizon"] == "SWING" and i["catalog_id"]}
    swing_accounting = {}
    for t in templates:
        if "SWING" not in t["horizon_tags"]:
            continue
        row = next(r for r in rows if r["id"] == t["id"])
        disp, note = swing_disposition(row, implemented_swing)
        t["swing_disposition"] = disp
        t["swing_disposition_note"] = note
        swing_accounting[disp] = swing_accounting.get(disp, 0) + 1

    def count(tag, pred=lambda s: True):
        return sum(1 for t in templates if tag in t["horizon_tags"] and pred(t["readiness_by_horizon"][tag]))

    def horizon_block(tag, label):
        tagged = sum(1 for t in templates if tag in t["horizon_tags"])
        return {"label": label, "denominator_tagged_templates": tagged,
                "catalogued": tagged,
                "implemented_mapped_templates": count(tag, lambda s: s["implemented"]),
                "evaluator_verified_by_audit_templates": sum(
                    1 for i in impl_out if i["horizon"] == tag and i["evaluator_verified"]),
                "data_ready": 0, "backtested": 0, "paper_verified": 0,
                "deployed_on_main_revision": count(tag, lambda s: s["deployed_on_main_revision"]),
                "denominator_note": "family-level proto-horizon tag count; not validated per-template eligibility"}

    intraday = horizon_block("INTRADAY", "Intraday")
    swing = horizon_block("SWING", "Swing")
    fno = horizon_block("F&O", "F&O (separate program)")
    union = sum(1 for t in templates if "INTRADAY" in t["horizon_tags"] or "SWING" in t["horizon_tags"])
    overlap = sum(1 for t in templates if "INTRADAY" in t["horizon_tags"] and "SWING" in t["horizon_tags"])

    return {
        "schema": SCHEMA,
        "generated_by": "scripts/build_strategy_manifest.py",
        "base_ref": "origin/dev (manifest is docs+script; swing evaluators present on dev, intraday evaluators also present on dev)",
        "catalog": {
            "source": "docs/mintick-mind/MODELS_AND_STRATEGIES.md",
            "origin_commit": "547d733a9",
            "origin_branch": "origin/docs/mintick-mind-implementation-blueprint-20261109",
            "sha256": sha,
            "templates": TOTAL_TEMPLATES,
            "families": len(families),
            "family_declared_counts": {k: v["declared"] for k, v in families.items()},
            "not_substantiated": "No per-template horizon/eligibility declaration exists in the catalog; horizons are family-level tags.",
        },
        "swing_142_reconciliation": {
            "swing_tag_templates": sum(1 for t in templates if "SWING" in t["horizon_tags"]),
            "intraday_tag_templates": sum(1 for t in templates if "INTRADAY" in t["horizon_tags"]),
            "union_intraday_or_swing": union,
            "overlap_intraday_and_swing": overlap,
            "finding": "142 reproduces exactly as the number of templates whose family proto-horizon line contains 'Swing'. It includes non-equity families (Execution & Risk, AI & ML, Market Regime) and is a tag count, not a validated eligibility list.",
        },
        "horizon_counts": {"INTRADAY": intraday, "SWING": swing, "F&O": fno},
        "swing_accounting": {"tagged_templates": sum(swing_accounting.values()), "by_disposition": dict(sorted(swing_accounting.items()))},
        "overall": {
            "catalogued_ids": TOTAL_TEMPLATES,
            "implemented_catalog_ids_distinct": len({i["catalog_id"] for i in impl_out if i["catalog_id"]}),
            "executable_implementations_total": len(impl_out),
            "executable_unmapped_to_catalog": unmapped_impl,
            "data_ready_ids": 0,
            "backtested_ids": 0,
            "paper_verified_ids": 0,
            "deployed_on_main_revision_ids": len({i["catalog_id"] for i in impl_out if i["catalog_id"] and i["on_main_revision"]}),
        },
        "deployment": {
            "main_revision": MAIN_REVISION,
            "main_release_run": MAIN_RELEASE_RUN,
            "main_release_result": "success (deploy job incl. Java/DB/Flutter health and Gemini check); strategy scan output NOT verified",
            "public_web": "No minttick-public-web-deploy run exists for a5e5676 or fbf5d81; public site not republished from the intraday UI",
            "dev_only_swing": "SWING_* evaluators exist on origin/dev (13a88c6) only; not on origin/main",
            "branch_divergence": "origin/main has 54 commits not on origin/dev; origin/dev has 133 commits not on origin/main",
        },
        "implementations": impl_out,
        "templates": templates,
        "blockers": {"global_data": GLOBAL_DATA_BLOCKER},
    }


def main(argv: list[str]) -> int:
    manifest = build()
    payload = json.dumps(manifest, indent=2, ensure_ascii=False, sort_keys=False) + "\n"
    if "--check" in argv:
        if not OUT.is_file() or OUT.read_text(encoding="utf-8") != payload:
            print("manifest is stale: run scripts/build_strategy_manifest.py", file=sys.stderr)
            return 1
        missing = [i["code"] for i in manifest["implementations"] if not i["source_present_in_checkout"]]
        if missing:
            print(f"implementation sources missing: {missing}", file=sys.stderr)
            return 1
        print("strategy manifest OK:", manifest["overall"])
        return 0
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(payload, encoding="utf-8")
    print(json.dumps({"templates": manifest["overall"]["catalogued_ids"],
                      "horizons": {k: {kk: vv for kk, vv in v.items() if kk != "denominator_note"} for k, v in manifest["horizon_counts"].items()},
                      "swing_142": manifest["swing_142_reconciliation"]}, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
