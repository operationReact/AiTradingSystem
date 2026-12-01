#!/usr/bin/env python3
"""Reproduce the 232-row P00-02 engineering inventory; never freeze scope or certify."""
import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MANIFEST = ROOT / "backend/src/main/resources/mind/capability-manifest.v1.json"
PROPOSAL = ROOT / "backend/src/main/resources/intraday/intraday-strategy-classification.v1.json"
OUTPUT = ROOT / "docs/intraday/proposals/intraday-engineering-inventory.v1.tsv"
HEADER = ["strategy_id","name","family","asset_class","proposed_horizons","provisional_scope","required_data","catalogue_status","mapped_code","mapping_match","mapped_runtime","direction","engineering_disposition","work_key"]
WORK = {"IMPLEMENTATION_REQUIRED", "VARIANT_NEEDS_EXACT_RULE", "MAPPING_REVIEW_REQUIRED"}

def generate():
    items = [i for i in json.loads(MANIFEST.read_text())["items"] if i["kind"] == "STRATEGY"]
    by_id = {i["id"]: i for i in items}
    entries = json.loads(PROPOSAL.read_text())["entries"]
    if len(items) != 232 or len(by_id) != 232 or len(entries) != 232 or {e["strategyId"] for e in entries} != set(by_id):
        raise ValueError("Expected 232 unique matching catalogue IDs; version scope changes explicitly")
    rows = [HEADER]
    for e in sorted(entries, key=lambda x: x["strategyId"]):
        i = by_id[e["strategyId"]]
        if i["name"] != e["name"] or i["group"] != e["family"]:
            raise ValueError("Catalogue identity mismatch: " + e["strategyId"])
        k = i.get("implementation") or {}
        scope = e["intradayEligibilityProposal"]
        if scope != "ELIGIBLE_PROPOSED":
            disposition = scope
        elif k.get("runtime") == "JAVA_RISK_GATE":
            disposition = "RISK_GATE_NOT_ENTRY_STRATEGY"
        elif k.get("runtime") == "JAVA_DETERMINISTIC" and k.get("match") == "EXACT":
            disposition = "EXACT_MAPPING_NEEDS_EVALUATION"
        elif k.get("runtime") == "JAVA_DETERMINISTIC" and k.get("match") == "VARIANT":
            disposition = "VARIANT_NEEDS_EXACT_RULE"
        elif not k.get("code"):
            disposition = "IMPLEMENTATION_REQUIRED"
        else:
            disposition = "MAPPING_REVIEW_REQUIRED"
        horizons = e["supportedTradingHorizons"]
        rows.append([e["strategyId"], e["name"], e["family"], e["assetClass"],
                     ",".join(horizons) if isinstance(horizons, list) else horizons,
                     scope, "; ".join(e["requiredMarketData"]), i["status"],
                     k.get("code", "UNMAPPED"), k.get("match", "NONE"),
                     k.get("runtime", "NONE"), "UNRESOLVED", disposition,
                     "P03-07/" + e["strategyId"].removeprefix("strategy.") if disposition in WORK else "-"])
    if any(not isinstance(v, str) or any(c in v for c in "\t\r\n") for row in rows for v in row):
        raise ValueError("Unsafe inventory field")
    return "\n".join("\t".join(row) for row in rows) + "\n"

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    generated = generate()
    if args.check:
        if OUTPUT.read_text() != generated:
            raise SystemExit("Engineering inventory drift; regenerate and review")
    else:
        OUTPUT.write_text(generated)
    print("232 catalogue entries reconciled; no certification or frozen denominator asserted")

if __name__ == "__main__":
    main()
