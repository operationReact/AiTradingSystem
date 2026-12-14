"""Provider-neutral, offline 15-minute cash-equity opportunity research.

Do not use the close-to-close forward-return target for these next-open fills.
Train on frozen earlier sessions; score the later sessions once, without fitting
on them. No broker connections, order calls, portfolio returns or promotion.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
from collections import defaultdict
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

from .fingerprints import canonical_fingerprint
from .market_source import MarketResearchExport, load_market_export

VERSION = "intraday-next-open-opportunity.v1"
INDIA = ZoneInfo("Asia/Kolkata")
FEATURE_NAMES = (
    "return_1", "return_3", "range_over_close", "relative_volume_3", "session_progress",
)
FEE = 0.0005
SLIPPAGE = 0.0005
THRESHOLD = 0.55
MIN_SESSIONS = 100


@dataclass(frozen=True)
class Example:
    session: date
    decision_at: datetime
    outcome_at: datetime
    features: tuple[float, ...]
    net_bps: float

    @property
    def label(self) -> int:
        return int(self.net_bps > 0)


def examples(export: MarketResearchExport, expected_sessions: list[date]) -> list[Example]:
    if export.exchange != "NSE" or export.interval != "FIVE_MINUTE":
        raise ValueError("NSE five-minute cash equity required")
    if not expected_sessions or expected_sessions != sorted(set(expected_sessions)):
        raise ValueError("expected sessions must be sorted and unique")
    by_day = defaultdict(list)
    for candle in sorted(export.candles, key=lambda c: c.candle_time):
        by_day[candle.candle_time.astimezone(INDIA).date()].append(candle)
    if set(by_day) != set(expected_sessions):
        raise ValueError("missing or unexpected sessions")
    result = []
    for day in expected_sessions:
        bars = by_day[day]
        opened = datetime.combine(day, time(9, 15), INDIA)
        if len(bars) != 75:
            raise ValueError("incomplete regular session")
        for i, bar in enumerate(bars):
            values = (bar.open, bar.high, bar.low, bar.close, bar.volume)
            if (
                bar.candle_time != opened + timedelta(minutes=5 * i)
                or bar.available_at != bar.candle_time + timedelta(minutes=5)
                or bar.fetched_at < bar.available_at
                or not all(math.isfinite(v) and v > 0 for v in values)
                or bar.high < max(bar.open, bar.close, bar.low)
                or bar.low > min(bar.open, bar.close)
            ):
                raise ValueError("invalid session candle")
        # 66 examples per complete session; all features observed before next open.
        # Last exit is no later than the 15:15 square-off boundary.
        for i in range(3, 69):
            now, entry, exit_bar = bars[i], bars[i + 1], bars[i + 3]
            past_volume = sum(b.volume for b in bars[i - 3:i]) / 3
            features = (
                now.close / bars[i - 1].close - 1,
                now.close / bars[i - 3].close - 1,
                (now.high - now.low) / now.close,
                now.volume / past_volume,
                (i + 1) / 75,
            )
            buy = entry.open * (1 + SLIPPAGE)
            sell = exit_bar.close * (1 - SLIPPAGE)
            net_bps = (sell - buy - FEE * (buy + sell)) / buy * 10_000
            if not all(math.isfinite(v) for v in (*features, net_bps)):
                raise ValueError("nonfinite opportunity example")
            result.append(Example(day, now.available_at, exit_bar.available_at, features, net_bps))
    return result


def _bucket(example: Example) -> tuple[str, str]:
    momentum = example.features[1]
    trend = "UP" if momentum >= 0.002 else "DOWN" if momentum <= -0.002 else "FLAT"
    return trend, "HIGH_RANGE" if example.features[2] >= 0.005 else "LOW_RANGE"


def fit_probability_baseline(train: list[Example]) -> dict:
    if not train:
        raise ValueError("training data required")
    counts = defaultdict(lambda: [0, 0])
    for example in train:
        counts[_bucket(example)][0] += 1
        counts[_bucket(example)][1] += example.label
    return {
        "unconditional": (sum(e.label for e in train) + 1) / (len(train) + 2),
        "buckets": [
            {"momentum": k[0], "range": k[1], "n": n, "probability": (wins + 1) / (n + 2)}
            for k, (n, wins) in sorted(counts.items())
        ],
    }


def baseline_probabilities(model: dict, rows: list[Example]) -> list[float]:
    mapping = {
        (b["momentum"], b["range"]): b["probability"]
        for b in model["buckets"] if b["n"] >= 30
    }
    return [mapping.get(_bucket(e), model["unconditional"]) for e in rows]


def metrics(rows: list[Example], probabilities: list[float]) -> dict:
    from sklearn.metrics import brier_score_loss, roc_auc_score

    labels = [e.label for e in rows]
    if len(rows) != len(probabilities) or len(set(labels)) != 2:
        raise ValueError("complete holdout predictions and both classes required")
    if any(not math.isfinite(p) or not 0 <= p <= 1 for p in probabilities):
        raise ValueError("invalid predicted probability")
    selected = [e.net_bps for e, p in zip(rows, probabilities, strict=True) if p >= THRESHOLD]
    return {
        "rows": len(rows),
        "roc_auc": float(roc_auc_score(labels, probabilities)),
        "brier_score": float(brier_score_loss(labels, probabilities)),
        "selected_examples": len(selected),
        "selected_mean_net_bps": sum(selected) / len(selected) if selected else None,
        "all_mean_net_bps": sum(e.net_bps for e in rows) / len(rows),
    }


def train_research(
    training: MarketResearchExport,
    holdout: MarketResearchExport,
    training_sessions: list[date],
    holdout_sessions: list[date],
    output: Path,
) -> dict:
    """Persist model weights and evidence locally; caller must use private authorized storage."""
    import catboost
    import lightgbm

    if (
        training.instrument_id != holdout.instrument_id
        or training.trading_symbol != holdout.trading_symbol
        or training.exchange != holdout.exchange
        or training.symbol_token != holdout.symbol_token
        or training.catalogue_version != holdout.catalogue_version
        or set(training.provider_sources) != set(holdout.provider_sources)
        or training.to_exclusive > holdout.from_inclusive
        or len(training_sessions) < MIN_SESSIONS
        or len(holdout_sessions) < MIN_SESSIONS
    ):
        raise ValueError("frozen same-instrument nonoverlapping training/holdout required")
    train = examples(training, training_sessions)
    test = examples(holdout, holdout_sessions)
    if max(e.outcome_at for e in train) >= min(e.decision_at for e in test):
        raise ValueError("training outcome overlaps holdout")
    y = [e.label for e in train]
    if len(set(y)) != 2 or len({e.label for e in test}) != 2:
        raise ValueError("both partitions need positive and negative labels")
    x = [list(e.features) for e in train]
    xt = [list(e.features) for e in test]
    statistical = fit_probability_baseline(train)
    lgb = lightgbm.LGBMClassifier(
        n_estimators=120, learning_rate=0.05, num_leaves=15, max_depth=5,
        reg_lambda=1.0, random_state=42, n_jobs=1, verbosity=-1,
        deterministic=True, force_col_wise=True,
    )
    cat = catboost.CatBoostClassifier(
        iterations=120, learning_rate=0.05, depth=5, random_seed=42,
        thread_count=1, verbose=False, allow_writing_files=False,
    )
    lgb.fit(x, y, feature_name=list(FEATURE_NAMES))
    cat.fit(x, y)
    reports = {
        "UNCONDITIONAL": metrics(test, [statistical["unconditional"]] * len(test)),
        "STATISTICAL": metrics(test, baseline_probabilities(statistical, test)),
        "LIGHTGBM": metrics(test, [float(p[1]) for p in lgb.predict_proba(xt)]),
        "CATBOOST": metrics(test, [float(p[1]) for p in cat.predict_proba(xt)]),
    }
    output.mkdir(mode=0o700, parents=False, exist_ok=False)
    (output / "statistical.json").write_text(
        json.dumps(statistical, sort_keys=True), encoding="utf-8"
    )
    lgb.booster_.save_model(str(output / "lightgbm.txt"))
    cat.save_model(str(output / "catboost.cbm"))
    manifest = {
        "contract": VERSION,
        "feature_names": list(FEATURE_NAMES),
        "training_export_fingerprint": canonical_fingerprint(training.model_dump(mode="json")),
        "holdout_export_fingerprint": canonical_fingerprint(holdout.model_dump(mode="json")),
        "training_sessions": [d.isoformat() for d in training_sessions],
        "holdout_sessions": [d.isoformat() for d in holdout_sessions],
        "train_examples": len(train),
        "source_lineage": sorted(training.provider_sources),
        "fee_per_side": FEE,
        "slippage_per_side": SLIPPAGE,
        "probability_threshold": THRESHOLD,
        "library_versions": {"lightgbm": lightgbm.__version__, "catboost": catboost.__version__},
        "reports": reports,
        "artifact_sha256": {
            name: hashlib.sha256((output / name).read_bytes()).hexdigest()
            for name in ("statistical.json", "lightgbm.txt", "catboost.cbm")
        },
        "status": "RESEARCH_ONLY",
        "promotion_allowed": False,
        "can_authorize_capital": False,
    }
    manifest["fingerprint"] = canonical_fingerprint(manifest)
    (output / "manifest.json").write_text(json.dumps(manifest, sort_keys=True), encoding="utf-8")
    return manifest


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("training_export", type=Path)
    parser.add_argument("holdout_export", type=Path)
    parser.add_argument("calendar_manifest", type=Path)
    parser.add_argument("output_dir", type=Path)
    args = parser.parse_args()
    calendar = json.loads(args.calendar_manifest.read_text(encoding="utf-8"))
    result = train_research(
        load_market_export(args.training_export),
        load_market_export(args.holdout_export),
        [date.fromisoformat(s) for s in calendar["training_sessions"]],
        [date.fromisoformat(s) for s in calendar["holdout_sessions"]],
        args.output_dir,
    )
    print(json.dumps({"status": result["status"], "fingerprint": result["fingerprint"],
                      "reports": result["reports"]}, sort_keys=True))


if __name__ == "__main__":
    main()
