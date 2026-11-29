# RELIANCE-EQ swing pilot — research-only diagnostic (not certified)

- Dataset: `reliance-417378-ohlcv-v1`, instrument 417378 (NSE, RELIANCE-EQ, token 2885), 535 ONE_DAY bars, 2024-10-01 to 2026-11-27 (IST). sha256 `c45371fdaf0c80b79d1336667c7d50cdec75a37afa4120011df197b8f10d3978`. Stored in `s3://aitrading-paper-releases-098859530205/datasets/reliance-417378-ohlcv-v1/`.
- Code: `origin/dev` at `f0d743c8e`. Harness: `scripts/swing_pilot/PilotHarness.java`.
- Evaluation window: 2025-12-01 (IST) to 2026-11-27; warmup from 2024-10-01.
- Costs: 30,000 capital, 2% risk per trade, fee 0.03%, sell tax 0.10%, slippage 0.05%, liquidity gate: prior-20-bar mean volume >= 100,000.
- Calendar: NOT certified. 2024-11-20 unexplained; 15 dates in 2026 unverified; weekend sessions 2025-02-01, 2026-02-01, 2026-11-08 unverified. Official NSE circulars returned HTTP 403.
- Corporate actions: no evidence table rows; no close-to-close move over 12%. Provider adjustment status unknown.
- Result columns: `in_window_signals` counts evaluator candidates on evaluation bars; `trades` are engine fills.
