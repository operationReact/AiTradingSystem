# RELIANCE-EQ swing pilot — diagnostic, not certified

## Dataset and calendar

- Dataset: `reliance-417378-ohlcv-v1`, instrument 417378, NSE `RELIANCE-EQ`, token 2885, interval `ONE_DAY`.
- Window: 2024-10-01 through 2026-11-27 (IST), 535 rows; SHA-256 `c45371fdaf0c80b79d1336667c7d50cdec75a37afa4120011df197b8f10d3978`.
- Source label in the stored rows: `ANGEL_ONE_SMARTAPI`. Object: `s3://aitrading-paper-releases-098859530205/datasets/reliance-417378-ohlcv-v1/reliance_417378_ohlcv_2024-10-01_2026-11-27.csv`.
- Structural checks: 535 unique, strictly ordered session dates; zero OHLC relationship violations. All 32 absent weekdays match NSE cash-market closures; the three weekend rows (2025-02-01, 2026-02-01, 2026-11-08) match official special sessions. The calendar exceptions and primary NSE circular references are recorded in `reliance-417378-v1-calendar.csv`.
- Paper-database coverage: all ten pilot symbols have 535 unique dates from 2024-10-01 through 2026-11-27, zero duplicate date rows, zero OHLC violations, and the same session-date set as RELIANCE-EQ. Every row is labeled `ANGEL_ONE_SMARTAPI`; counts and instrument IDs are in `pilot-universe-coverage-2026-11-29.tsv`. This verifies coverage/shape, not corporate-action adjustment or investability.
- Recheck with `python3 scripts/swing_pilot/validate_dataset.py /path/to/reliance_417378_ohlcv_2024-10-01_2026-11-27.csv`.

## Corporate-action status — still a data gate

NSE records a 1:1 Reliance bonus with an ex-date of 2024-10-28 ([NSE F&O circular](https://nsearchives.nseindia.com/content/circulars/FAOP64621.pdf); [RIL allotment disclosure](https://www.ril.com/sites/default/files/2024-10/SE_29102024.pdf)). The CSV has a 2024-10-25 close of ₹1,327.85 and a 2024-10-28 open of ₹1,337.00, so its pre-ex-date prices visibly appear back-adjusted. That is evidence of price adjustment for this event, not proof of the provider's adjustment methodology. [SmartAPI's documented candle response](https://smartapi.angelone.in/docs) contains OHLCV fields but does not state a corporate-action adjustment policy. Volume adjustment and dividend treatment are not established. Consequently this dataset is calendar-reconciled but **not yet certified for performance claims or PAPER eligibility**. Before certification, compare price and volume against an authoritative adjusted dataset or document and validate the complete corporate-action adjustment pipeline.

## Backtest method

- Code revision: `f0d743c8ee32cf58736ab6ee23eb2d1e33684177` (`dev` at the time of the original run).
- Evaluation entry window: 2025-12-01 through the final available session, 2026-11-27; 246 daily bars. Earlier bars are warmup only.
- Each strategy is evaluated independently with a fresh ₹30,000 starting balance, 2% risk per trade, 0.03% fee per leg, 0.10% sell-side charge, 0.05% slippage on both fills, and prior-20 completed-bar mean-volume gate of 100,000 shares.
- The modeled costs are incomplete approximations: the run does not separately model exchange transaction charges, GST, SEBI charges, buy-side stamp duty, brokerage minimums, or their historical rate changes. Its reported net P&L is net only of the listed assumptions and should not be presented as fully net of Indian cash-equity costs.
- Entry is at the next session's open after a completed-bar signal. The engine applies stop-first when stop and target are both touched, handles open gaps, and avoids using entry-session full-day volume for the liquidity gate.
- `entry_window_candidates` counts raw signals on the prior completed bar whose next-session entry date is inside the evaluation window. These are not fills: liquidity, bracket validity, and one-open-position rules may reject or defer them. `trades` are engine fills.
- The strategy P&Ls are separate simulations. Their sum is not a portfolio backtest: no shared capital, cross-strategy position conflict, or portfolio-level risk/cost model was simulated.

## Results

`reliance-417378-v1-results.tsv` contains the regenerated RELIANCE-only per-strategy figures. It reports 52 fills: two strategy runs have positive P&L, 13 negative, and four produce no fills. The arithmetic sum of independent P&Ls is -₹11,307.23, but that is not a portfolio result: each run starts with its own ₹30,000, and there is no shared capital or simultaneous-position simulation. The candidate-count column now evaluates each prior completed bar against its following in-window entry day; candidates remain distinct from executed fills. The other nine symbols are covered in the database but have not yet been backtested.

This is one symbol and roughly one year of evaluation. No strategy is certified or enabled for PAPER/LIVE from this pilot. Calendar reconciliation does not resolve corporate-action adjustment, universe survivorship, transaction-cost completeness, out-of-sample robustness, or multi-symbol portfolio behavior.
