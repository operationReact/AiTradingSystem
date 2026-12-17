"""One-shot offline training entrypoint for the owner-private pilot bundle.

No networking or database access. The caller supplies normalized exports and
an empty private output directory. All results remain research-only.
"""
from __future__ import annotations

import argparse
import json
from datetime import date
from pathlib import Path

from .intraday_opportunity_training import train_research
from .market_source import MarketResearchExport

CONTRACT = "mind-private-opportunity-pilot.v1"


def train_bundle(bundle: dict, output: Path) -> dict:
    if (
        bundle.get("contract") != CONTRACT
        or bundle.get("cohort") != "PRE_CAS_200_V1"
        or bundle.get("symbol") != "ABB-EQ"
        or bundle.get("holdoutPreviouslyObserved") is not True
    ):
        raise ValueError("expected the fixed exploratory private ABB pilot")
    dates = bundle["calendar"]
    training_dates = [date.fromisoformat(d) for d in dates["training_sessions"]]
    holdout_dates = [date.fromisoformat(d) for d in dates["holdout_sessions"]]
    if (
        len(training_dates) != 100
        or len(holdout_dates) != 100
        or training_dates[0] != date(2025, 10, 7)
        or holdout_dates[-1] != date(2026, 7, 31)
        or max(training_dates) >= min(holdout_dates)
    ):
        raise ValueError("expected frozen 100+100 session cohort")
    training = MarketResearchExport.model_validate(bundle["exports"]["training"])
    holdout = MarketResearchExport.model_validate(bundle["exports"]["holdout"])
    if training.trading_symbol != "ABB-EQ" or holdout.trading_symbol != "ABB-EQ":
        raise ValueError("instrument mismatch")
    manifest = train_research(training, holdout, training_dates, holdout_dates, output)
    receipt = {
        "contract": CONTRACT,
        "cohort": bundle["cohort"],
        "symbol": bundle["symbol"],
        "evaluator_revision": bundle["evaluatorRevision"],
        "holdout_previously_observed": True,
        "status": "EXPLORATORY_RESEARCH_ONLY",
        "promotion_allowed": False,
        "capital_authority": False,
        "manifest_fingerprint": manifest["fingerprint"],
        "train_examples": manifest["train_examples"],
        "reports": manifest["reports"],
        "artifact_sha256": manifest["artifact_sha256"],
    }
    (output / "pilot-receipt.json").write_text(
        json.dumps(receipt, sort_keys=True, allow_nan=False), encoding="utf-8"
    )
    return receipt


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if args.bundle.stat().st_size > 16 * 1024 * 1024:
        raise ValueError("pilot bundle exceeds size limit")
    receipt = train_bundle(json.loads(args.bundle.read_text(encoding="utf-8")), args.output)
    print(json.dumps(receipt, sort_keys=True, allow_nan=False))


if __name__ == "__main__":
    main()
