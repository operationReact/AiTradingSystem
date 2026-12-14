from datetime import date, timedelta
from unittest.mock import Mock

import pytest

from aitrading_intelligence import intraday_opportunity_bundle as pilot


def calendar():
    start = date(2025, 10, 7)
    end = date(2026, 7, 31)
    first = [(start + timedelta(days=i)).isoformat() for i in range(100)]
    last = [(end - timedelta(days=99-i)).isoformat() for i in range(100)]
    return {"training_sessions": first, "holdout_sessions": last}


def test_requires_private_fixed_cohort_and_exploratory_flag(tmp_path):
    with pytest.raises(ValueError, match="fixed exploratory"):
        pilot.train_bundle({"contract": pilot.CONTRACT}, tmp_path / "out")
    bundle = {"contract": pilot.CONTRACT, "cohort": "PRE_CAS_200_V1",
              "symbol": "ABB-EQ", "holdoutPreviouslyObserved": True,
              "calendar": {"training_sessions": [], "holdout_sessions": []}}
    with pytest.raises(ValueError, match="100"):
        pilot.train_bundle(bundle, tmp_path / "out")


def test_committed_receipt_keeps_model_evidence_research_only(tmp_path, monkeypatch):
    bundle = {"contract": pilot.CONTRACT, "cohort": "PRE_CAS_200_V1",
              "symbol": "ABB-EQ", "holdoutPreviouslyObserved": True,
              "evaluatorRevision": "a" * 40, "calendar": calendar(),
              "exports": {"training": {}, "holdout": {}}}
    export = Mock(trading_symbol="ABB-EQ")
    monkeypatch.setattr(pilot.MarketResearchExport, "model_validate", lambda _: export)
    result = {"fingerprint": "b" * 64, "train_examples": 6600,
              "reports": {"LIGHTGBM": {"brier_score": 0.2},
                          "CATBOOST": {"brier_score": 0.21}},
              "artifact_sha256": {"lightgbm.txt": "c" * 64}}
    fit = Mock(return_value=result)
    monkeypatch.setattr(pilot, "train_research", fit)
    output = tmp_path / "model"
    output.mkdir()
    receipt = pilot.train_bundle(bundle, output)
    fit.assert_called_once()
    assert receipt["holdout_previously_observed"] is True
    assert receipt["promotion_allowed"] is False
    assert receipt["capital_authority"] is False
    assert receipt["reports"] == result["reports"]
    assert (output / "pilot-receipt.json").is_file()
