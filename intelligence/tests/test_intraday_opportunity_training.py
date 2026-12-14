import hashlib
import json
from datetime import date, datetime, time, timedelta
from uuid import UUID
from zoneinfo import ZoneInfo

import pytest

from aitrading_intelligence import intraday_opportunity_training as training
from aitrading_intelligence.intraday_opportunity_training import (
    baseline_probabilities,
    examples,
    fit_probability_baseline,
)
from aitrading_intelligence.market_source import MarketResearchExport, ResearchCandle

INDIA = ZoneInfo("Asia/Kolkata")
DAY = date(2025, 10, 7)


def export(day=DAY, source="SOURCE_A", future_bump=False, missing=False):
    start = datetime.combine(day, time(9, 15), INDIA)
    candles = []
    for i in range(75):
        if missing and i == 10:
            continue
        opened = start + timedelta(minutes=5 * i)
        price = 100 + 0.1 * i + (10 if future_bump and i == 6 else 0)
        candles.append(
            ResearchCandle(
                candle_time=opened,
                available_at=opened + timedelta(minutes=5),
                open=price,
                high=price + 0.2,
                low=price - 0.2,
                close=price,
                volume=1000 + 10 * i,
                source=source,
                fetched_at=start + timedelta(days=1),
            )
        )
    return MarketResearchExport(
        contract_version="market-history.v1",
        generated_at=start + timedelta(days=1),
        instrument_id=1,
        exchange="NSE",
        trading_symbol="TEST-EQ",
        symbol_token="123",
        catalogue_version=UUID("12345678-1234-1234-1234-123456789abc"),
        interval="FIVE_MINUTE",
        from_inclusive=start,
        to_exclusive=start + timedelta(hours=7),
        data_cutoff=candles[-1].available_at,
        provider_sources=[source],
        candles=candles,
    )


def test_provider_name_does_not_change_features_or_targets():
    first = examples(export(source="SOURCE_A"), [DAY])
    second = examples(export(source="SOURCE_B"), [DAY])
    assert first == second
    assert len(first) == 66
    assert first[0].decision_at.time() == time(9, 35)
    assert first[-1].outcome_at.time() == time(15, 15)
    assert all(row.decision_at < row.outcome_at for row in first)


def test_future_price_changes_label_not_prior_features():
    initial = examples(export(), [DAY])[0]
    changed = examples(export(future_bump=True), [DAY])[0]
    assert initial.features == changed.features
    assert initial.net_bps != changed.net_bps
    assert initial.label == 0 and changed.label == 1


def test_net_returns_include_both_sides_of_fees_and_slippage():
    row = examples(export(), [DAY])[0]
    buy = 100.4 * 1.0005
    sell = 100.6 * 0.9995
    assert row.net_bps == pytest.approx((sell - buy - 0.0005 * (buy + sell)) / buy * 10000)


def test_missing_session_or_bar_rejected():
    with pytest.raises(ValueError, match="incomplete regular session"):
        examples(export(missing=True), [DAY])
    with pytest.raises(ValueError, match="missing or unexpected sessions"):
        examples(export(), [DAY, DAY + timedelta(days=1)])


def test_bucket_baseline_fits_training_only():
    train = examples(export(), [DAY])
    fitted = fit_probability_baseline(train)
    before = baseline_probabilities(fitted, train)
    changed = examples(export(future_bump=True), [DAY])
    after = baseline_probabilities(fitted, changed)
    assert before[0] == after[0]
    assert 0 < fitted["unconditional"] < 1


def test_native_models_persist_with_digest_and_research_only_manifest(tmp_path, monkeypatch):
    # The reduced session requirement is restricted to this synthetic software test.
    monkeypatch.setattr(training, "MIN_SESSIONS", 1)
    later = DAY + timedelta(days=1)
    output = tmp_path / "models"
    report = training.train_research(
        export(future_bump=True), export(day=later, future_bump=True),
        [DAY], [later], output,
    )
    assert report["train_examples"] == 66
    assert set(report["reports"]) == {"UNCONDITIONAL", "STATISTICAL", "LIGHTGBM", "CATBOOST"}
    assert report["promotion_allowed"] is False
    assert report["can_authorize_capital"] is False
    assert json.loads((output / "manifest.json").read_text()) == report
    for name, digest in report["artifact_sha256"].items():
        assert hashlib.sha256((output / name).read_bytes()).hexdigest() == digest
    with pytest.raises(ValueError, match="nonoverlapping"):
        training.train_research(
            export(future_bump=True), export(future_bump=True),
            [DAY], [DAY], tmp_path / "overlap",
        )
