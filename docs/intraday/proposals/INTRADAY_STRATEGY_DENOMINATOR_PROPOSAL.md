# Intraday strategy denominator — classification PROPOSAL (P00-02)

**Status: PROPOSAL AWAITING OWNER APPROVAL. Nothing here is frozen, certified, or authoritative.**

This proposal addresses P00-02 ("freeze full intraday strategy catalogue; frozen intended intraday denominator, IDs and dispositions") by preparing — not freezing — a machine-readable classification of all 232 catalogue strategies. The owner must approve it against the canonical Notion/Figma plan before any intraday denominator is frozen.

## How it was produced (substantiated, not invented)
- `backend/src/main/resources/mind/capability-manifest.v1.json` — committed, `--check`-enforced audit: per-strategy ID, name, family, implementation status, blocker code, required market data, evidence and missing items.
- `apps/trading_client/lib/src/features/mintick_mind/data/mind_fixtures.dart` — per-**family** horizon `modes` (Intraday / Swing / Delivery / Long-Term / Research / F&O). These are coarse family-level hints, **not** an authoritative per-strategy horizon decision.
- Generator: `scripts/intraday/build_strategy_classification_proposal.py` → `intraday-strategy-classification-proposal.v1.json` (232 entries). Re-runnable and deterministic.

Every attribute is sourced, derived-with-rationale, or explicitly `UNRESOLVED` (required indicators, candle intervals and warmup are not enumerated per strategy in any committed source, so they are UNRESOLVED pending the canonical spec). Certification status is `NOT_CERTIFIED` for all 232 — the independent certification adapter is `NOT_CONNECTED`. A strategy may carry multiple horizons; the categories are not treated as mutually exclusive.

## Proposed intraday denominator (for approval — not frozen)
Of 232 strategies:

| Bucket | Count | Meaning |
|---|---:|---|
| ELIGIBLE_PROPOSED | 103 | Family modes include Intraday and the only required data is OHLCV candles already collectable intraday. |
| INTRADAY_HORIZON_BUT_DATA_BLOCKED | 32 | Family modes include Intraday but the strategy needs data beyond intraday OHLCV (option chain, F&O/OI, order-book depth, fundamentals, breadth/macro) or is rights-blocked. |
| NOT_INTRADAY | 97 | Family modes do not include Intraday (e.g. Statistical Arbitrage, Fundamental, Factor, Futures, Options families). |
| UNRESOLVED | 0 | No family lacked a catalogue mode in this snapshot. |

**Proposed intended intraday denominator = 103 (ELIGIBLE_PROPOSED), with 32 more reachable once their data feeds exist.** This is a proposal; the owner must confirm the horizon source of truth (canonical Notion/Figma) and approve or correct the 103/32/97 split before P00-02 is frozen and a receipt is recorded.

## What this is not
- Not a freeze: no receipt is posted and P00-02 stays IN_PROGRESS.
- Not authoritative horizons: derived from coarse family modes; the owner's canonical classification governs.
- Not a certification: implementation status ≠ certification; all are NOT_CERTIFIED.
