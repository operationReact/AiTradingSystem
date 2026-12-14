"""Create synthetic data for the isolated ARM64 runtime smoke test only."""
import json
import math
import sys
from datetime import date, datetime, time, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

INDIA = ZoneInfo("Asia/Kolkata")


def make_bundle():
    start, end = date(2025, 10, 7), date(2026, 7, 31)
    weekdays = [
        start + timedelta(days=i)
        for i in range((end-start).days+1)
        if (start+timedelta(days=i)).weekday() < 5
    ]
    training, holdout = weekdays[:100], weekdays[-100:]
    assert training[-1] < holdout[0]
    generated = datetime(2026, 12, 1, tzinfo=timezone.utc)

    def export(days):
        candles = []
        for j, session in enumerate(days):
            opened = datetime.combine(session, time(9, 15), INDIA)
            for i in range(75):
                ts = opened + timedelta(minutes=i*5)
                # Deliberately synthetic two-class price path, not a return forecast.
                price = 100 + math.sin((i+j*3)*0.25)
                candles.append({
                    "candleTime": ts.isoformat(),
                    "availableAt": (ts+timedelta(minutes=5)).isoformat(),
                    "fetchedAt": generated.isoformat(),
                    "open": price,
                    "high": price+0.05,
                    "low": price-0.05,
                    "close": price,
                    "volume": 1000+i*3+j,
                    "source": "SYNTHETIC_TEST",
                })
        return {
            "contractVersion": "market-history.v1",
            "generatedAt": generated.isoformat(),
            "instrumentId": 1, "exchange": "NSE", "tradingSymbol": "ABB-EQ",
            "symbolToken": "SYNTHETIC", "catalogueVersion": "12345678-1234-1234-1234-123456789abc",
            "interval": "FIVE_MINUTE",
            "fromInclusive": candles[0]["candleTime"],
            "toExclusive": candles[-1]["availableAt"],
            "dataCutoff": candles[-1]["availableAt"],
            "providerSources": ["SYNTHETIC_TEST"], "candles": candles,
        }

    return {
        "contract": "mind-private-opportunity-pilot.v1",
        "cohort": "PRE_CAS_200_V1", "symbol": "ABB-EQ",
        "evaluatorRevision": "0"*40, "holdoutPreviouslyObserved": True,
        "calendar": {
            "training_sessions": [d.isoformat() for d in training],
            "holdout_sessions": [d.isoformat() for d in holdout],
        },
        "exports": {"training": export(training), "holdout": export(holdout)},
    }


if __name__ == "__main__":
    Path(sys.argv[1]).write_text(json.dumps(make_bundle(), allow_nan=False), encoding="utf-8")
