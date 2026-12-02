#!/usr/bin/env python3
"""Validate the pinned RELIANCE-EQ pilot CSV against NSE calendar exceptions."""

import argparse
import csv
import hashlib
from datetime import date, timedelta
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
CALENDAR = ROOT / "docs/strategies/pilot/reliance-417378-v1-calendar.csv"
EXPECTED_SHA256 = "c45371fdaf0c80b79d1336667c7d50cdec75a37afa4120011df197b8f10d3978"


def validate(csv_path: Path, require_pinned_hash: bool = True) -> dict:
    payload = csv_path.read_bytes()
    digest = hashlib.sha256(payload).hexdigest()
    if require_pinned_hash and digest != EXPECTED_SHA256:
        raise ValueError(f"dataset sha256 mismatch: {digest}")

    rows = []
    with csv_path.open(newline="", encoding="utf-8") as handle:
        for line_number, fields in enumerate(csv.reader(handle), start=1):
            if not fields or all(not field.strip() for field in fields):
                continue
            if len(fields) != 6:
                raise ValueError(f"line {line_number}: expected date,open,high,low,close,volume")
            day = date.fromisoformat(fields[0])
            o, h, low, close = map(float, fields[1:5])
            volume = int(fields[5])
            if min(o, h, low, close) <= 0 or low > min(o, close) or h < max(o, close) or low > h:
                raise ValueError(f"line {line_number}: invalid OHLC relationship")
            if volume < 0:
                raise ValueError(f"line {line_number}: volume must be non-negative")
            rows.append((day, o, h, low, close, volume))

    dates = [row[0] for row in rows]
    if not dates:
        raise ValueError("dataset is empty")
    if dates != sorted(set(dates)):
        raise ValueError("dates must be strictly chronological and unique")

    exceptions = {}
    with CALENDAR.open(newline="", encoding="utf-8") as handle:
        for item in csv.DictReader(handle):
            day = date.fromisoformat(item["date"])
            if day in exceptions:
                raise ValueError(f"duplicate calendar exception: {day}")
            exceptions[day] = item

    start, end = dates[0], dates[-1]
    closed = {day for day, item in exceptions.items() if item["status"] == "CLOSED"}
    special = {day for day, item in exceptions.items() if item["status"] == "OPEN_SPECIAL"}
    expected = set()
    day = start
    while day <= end:
        if day.weekday() < 5 and day not in closed:
            expected.add(day)
        day += timedelta(days=1)
    expected.update(day for day in special if start <= day <= end)

    actual = set(dates)
    missing = sorted(expected - actual)
    unexpected = sorted(actual - expected)
    if missing or unexpected:
        raise ValueError(f"session mismatch: missing={missing}, unexpected={unexpected}")

    return {
        "sha256": digest,
        "rows": len(rows),
        "start": start.isoformat(),
        "end": end.isoformat(),
        "weekday_closures": sum(1 for day in closed if start <= day <= end and day.weekday() < 5),
        "special_sessions": sorted(day.isoformat() for day in special if start <= day <= end),
        "weekend_special_sessions": sorted(day.isoformat() for day in special if start <= day <= end and day.weekday() >= 5),
        "ohlc_violations": 0,
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("csv", type=Path)
    parser.add_argument("--allow-unpinned-hash", action="store_true")
    args = parser.parse_args()
    result = validate(args.csv, require_pinned_hash=not args.allow_unpinned_hash)
    for key, value in result.items():
        print(f"{key}={value}")
