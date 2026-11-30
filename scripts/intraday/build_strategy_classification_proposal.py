#!/usr/bin/env python3
"""Generate the P00-02 Intraday strategy classification PROPOSAL (not a freeze).

Joins the committed capability manifest (authoritative in-repo implementation audit) with the
Flutter catalogue's per-family horizon modes. Every attribute is either sourced from a committed
file, derived with an explicit rationale, or marked "UNRESOLVED" when no committed evidence exists.
The output is a proposal awaiting owner approval; it freezes nothing and invents no count.

Run:  python3 scripts/intraday/build_strategy_classification_proposal.py
"""
import json
import re
import pathlib

ROOT = pathlib.Path(__file__).resolve().parents[2]
MANIFEST = ROOT / "backend/src/main/resources/mind/capability-manifest.v1.json"
FIXTURES = ROOT / "apps/trading_client/lib/src/features/mintick_mind/data/mind_fixtures.dart"
OUT_JSON = ROOT / "docs/intraday/proposals/intraday-strategy-classification-proposal.v1.json"
OUT_MD = ROOT / "docs/intraday/proposals/INTRADAY_STRATEGY_DENOMINATOR_PROPOSAL.md"
OUT_RESOURCE = ROOT / "backend/src/main/resources/intraday/intraday-strategy-classification.v1.json"

HORIZON_TOKENS = {"Intraday": "INTRADAY", "Swing": "SWING", "Delivery": "DELIVERY",
                  "Long-Term": "LONG_TERM"}


def family_modes():
    text = FIXTURES.read_text()
    block = text[text.index("_catalog = "):]
    block = block[:block.index("];")]
    modes = {}
    for fam, mode, _names in re.findall(r"\('([^']*)',\s*'([^']*)',\s*'([^']*)'\)", block):
        modes[fam] = mode
    return modes


def horizons_for(mode_str):
    toks = mode_str.split()
    horizons = [HORIZON_TOKENS[t] for t in toks if t in HORIZON_TOKENS]
    research_only = ("Research" in toks) and not horizons
    return horizons, research_only, ("F&O" in toks or "F&O" in mode_str)


def main():
    manifest = json.loads(MANIFEST.read_text())
    modes = family_modes()
    strategies = [i for i in manifest["items"] if i["kind"] == "STRATEGY"]

    entries = []
    counts = {"ELIGIBLE_PROPOSED": 0, "INTRADAY_HORIZON_BUT_DATA_BLOCKED": 0,
              "NOT_INTRADAY": 0, "UNRESOLVED": 0}
    for s in strategies:
        family = s.get("group")
        mode_str = modes.get(family)
        required = s.get("requiredInputs", [])
        ohlcv_only = required == ["OHLCV candles"]
        derivatives = bool(re.search(r"OPTION|F_O|FUTURES|GREEKS", str(s.get("blockerCode")) or "")) \
            or family in {"Futures", "Options — Directional", "Options — Volatility", "Options — Hedging"}

        if mode_str is None:
            horizons, research_only, fno = [], False, derivatives
            intraday_elig = "UNRESOLVED"
            rationale = "Family not found in catalogue modes; horizon unresolved."
        else:
            horizons, research_only, fno = horizons_for(mode_str)
            if "INTRADAY" not in horizons:
                intraday_elig = "NOT_INTRADAY"
                rationale = f"Catalogue family modes '{mode_str}' do not include Intraday."
            elif ohlcv_only and s["status"] != "RIGHTS_BLOCKED":
                intraday_elig = "ELIGIBLE_PROPOSED"
                rationale = (f"Family modes include Intraday and required data is OHLCV candles only "
                             f"(status {s['status']}).")
            else:
                intraday_elig = "INTRADAY_HORIZON_BUT_DATA_BLOCKED"
                rationale = (f"Family modes include Intraday but required data beyond intraday OHLCV "
                             f"({required}) / status {s['status']} blocks intraday certification.")
        counts[intraday_elig] = counts.get(intraday_elig, 0) + 1

        backtested = "Backtest evidence" not in s.get("missing", []) and s["status"] == "TESTED"
        entries.append({
            "strategyId": s["id"],
            "name": s["name"],
            "family": family,
            "assetClass": "DERIVATIVES" if (fno or derivatives) else "EQUITY",
            "supportedTradingHorizons": horizons if mode_str is not None else "UNRESOLVED",
            "researchOnly": research_only,
            "intradayEligibilityProposal": intraday_elig,
            "overnightHoldingRequired": (
                "UNRESOLVED" if mode_str is None else any(h in horizons for h in ("SWING", "DELIVERY", "LONG_TERM")) and "INTRADAY" not in horizons
            ),
            "requiredIndicators": "UNRESOLVED",            # not enumerated per-strategy in any committed source
            "requiredCandleIntervals": "UNRESOLVED",        # not specified per-strategy
            "minimumWarmupData": "UNRESOLVED",              # only implicit in the 6 implemented evaluators' code
            "implementationStatus": s["status"],
            "implementationBlocker": s.get("blockerCode"),
            "backtestingStatus": "HAS_BACKTEST_EVIDENCE" if backtested else "NOT_BACKTESTED",
            "certificationStatus": "NOT_CERTIFIED",         # independent certification adapter NOT_CONNECTED for all
            "requiredMarketData": required,
            "sourceReferences": s.get("evidence", []),
            "classificationRationale": rationale,
        })

    proposal = {
        "schema": "minttick.intraday.strategy-classification.proposal.v1",
        "status": "PROPOSAL_AWAITING_OWNER_APPROVAL",
        "note": ("Machine-generated proposal for P00-02. Horizons are derived from the Flutter "
                 "catalogue's per-FAMILY modes (coarse, not an authoritative per-strategy decision). "
                 "Nothing here is frozen or certified. Owner approval against the canonical Notion/Figma "
                 "plan is required before any intraday denominator is frozen."),
        "generatedFrom": [str(MANIFEST.relative_to(ROOT)), str(FIXTURES.relative_to(ROOT))],
        "totalStrategies": len(entries),
        "proposedIntradayDenominator": {
            "eligibleProposed": counts["ELIGIBLE_PROPOSED"],
            "intradayHorizonButDataBlocked": counts["INTRADAY_HORIZON_BUT_DATA_BLOCKED"],
            "notIntraday": counts["NOT_INTRADAY"],
            "unresolved": counts["UNRESOLVED"],
        },
        "entries": entries,
    }
    OUT_JSON.write_text(json.dumps(proposal, indent=2) + "\n")
    OUT_RESOURCE.write_text(json.dumps(proposal, indent=2) + "\n")
    print("wrote", OUT_JSON.relative_to(ROOT), "and", OUT_RESOURCE.relative_to(ROOT))
    print("total", len(entries), "counts", counts)
    assert len(entries) == 232, f"expected 232 strategies, got {len(entries)}"
    return proposal, counts


if __name__ == "__main__":
    main()
