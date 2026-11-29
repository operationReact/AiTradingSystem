# Swing batch 1 — daily rule specs (STR-003, STR-004, STR-013, STR-018)

Status: **PROPOSED SPEC, IMPLEMENTED, FIXTURE-TESTED ONLY**. The catalog (`docs/mintick-mind/MODELS_AND_STRATEGIES.md`) gives only the template name, a feature contract and a gate. The rules below use standard textbook indicator parameters. They are not sourced from the catalog and need product confirmation before any backtest result is interpreted.

Common invariants (all four):
- Interval `ONE_DAY` only; any other interval returns no candidate (`SwingSupport.notDaily`).
- Evaluates completed daily bars only. The latest bar in the supplied series is the decision bar; no bar after it is read.
- Long-only research candidate (`RESEARCH_CANDIDATE_ONLY`). A candidate is never an order.
- Stop = lowest low of the last 10 sessions, unless stated otherwise. Target = 2R above the decision close.
- Fails closed: warm-up shortfall, flat history, or an invalid stop/target (not stop < reference < target) yields no candidate.
- Deterministic: the same bars always give the same candidate.

| ID (catalog) | Code / version | Warm-up (bars) | Entry trigger (latest completed bar) | Stop | Target | Invalidation / exit | Reason codes |
|---|---|---|---|---|---|---|---|
| STR-013 RSI Momentum | `SWING_RSI_MOMENTUM_V1` / 1 | 52 | RSI(14) previous bar ≤ 50 and latest bar > 50; close > SMA(50) | lowest low of last 10 | 2R | Stop hit. No time exit in candidate. | `RSI14_CROSS_ABOVE_50`, `CLOSE_ABOVE_50_DAY_SMA` |
| STR-003 Supertrend | `SWING_SUPERTREND_FLIP_V1` / 1 | 40 | Supertrend(10, 3) trend previous bar = down, latest = up | Supertrend line (lower band) at latest bar | 2R | Stop hit, or trend returns to down. | `SUPERTREND_FLIP_TO_UPTREND` |
| STR-004 ADX Trend Strength | `SWING_ADX_DI_CROSS_V1` / 1 | 30 | +DI(14) previous ≤ −DI, latest > −DI; ADX(14) ≥ 25 | lowest low of last 10 | 2R | Stop hit. | `PLUS_DI_CROSS_ABOVE_MINUS_DI`, `ADX14_AT_LEAST_25` |
| STR-018 Stochastic Momentum | `SWING_STOCHASTIC_MOMENTUM_V1` / 1 | 52 | %K(14) previous ≤ %D(3), latest > %D; latest %K ≥ 50; close > SMA(50) | lowest low of last 10 | 2R | Stop hit. | `STOCH_K_CROSS_ABOVE_D`, `STOCH_K_AT_LEAST_50`, `CLOSE_ABOVE_50_DAY_SMA` |

Indicator definitions (implemented in `SwingRuleIndicators` and `SwingIndicators`):
- Stochastic %K = 100 × (close − LL(14)) / (HH(14) − LL(14)), 50 when the window has zero range. %D = mean of the last 3 %K values.
- ADX/DI: Wilder smoothing of true range and directional movement over 14 bars. ADX seeds from the first 14 DX values. Needs at least 2×14 bars.
- Supertrend: Wilder ATR(10). Basic bands = (high+low)/2 ± 3×ATR. Final bands ratchet per the standard rule. Trend flips up when close > previous final upper band, and down when close < previous final lower band.

Data requirements: validated daily OHLCV for the instrument, with adjusted closes and a calendar. Each evaluator reads only `high`, `low`, `close`. Volume is not used in these four rules.

## Known gaps in this batch

- **No no-signal or blocked outcome is persisted.** The evaluators return `Optional.empty()`. Coverage visibility (candidate / no-signal / blocked) is a scan-service responsibility and is not implemented for these rules.
- **Not backtested.** Positive fixtures prove the trigger logic on hand-built series. They do not measure edge. The real-data backtest needs the generic engine (liquidity leakage fixed on `claude/backtest-liquidity-pit-20261129`), validated data, and corporate-action adjustment.
- **Parameters are proposed.** RSI 14 / 50, Supertrend 10 / 3, ADX 14 / 25, Stochastic 14,3 / 50 are textbook defaults.
- **Other swing evaluators (`SWING_*` from PR #2089) are unchanged** and are still not validated against real data.

# Swing batch 2 — daily rule specs (STR-066, STR-067, STR-041)

Same status and invariants as batch 1: PROPOSED SPEC, IMPLEMENTED, FIXTURE-TESTED ONLY. Stacked on batch 1 because it reuses `SwingRuleIndicators`.

| ID (catalog) | Code / version | Warm-up | Entry trigger (latest completed bar) | Stop | Target | Reason codes |
|---|---|---|---|---|---|---|
| STR-066 Chaikin Money Flow | `SWING_CMF_ZERO_CROSS_V1` / 1 | 52 | CMF(20) previous ≤ 0, latest > 0; close > SMA(50) | lowest low of last 10 | 2R | `CMF20_CROSS_ABOVE_ZERO`, `CLOSE_ABOVE_50_DAY_SMA` |
| STR-067 Money Flow Index | `SWING_MFI_RECLAIM_V1` / 1 | 52 | MFI(14) previous ≤ 20, latest > 20; close > SMA(50) | lowest low of last 10 | 2R | `MFI14_RECLAIM_ABOVE_20`, `CLOSE_ABOVE_50_DAY_SMA` |
| STR-041 Keltner Mean Reversion | `SWING_KELTNER_LOWER_RECLAIM_V1` / 1 | 40 | previous close < lower band; latest close > latest lower band and > previous close. Lower band = EMA(20) − 2×ATR(10) | lowest low of last 5 | middle band EMA(20) if above close, else 2R | `CLOSE_RECLAIMED_KELTNER_LOWER`, `CLOSE_ABOVE_PRIOR_CLOSE` |

Definitions: CMF money-flow multiplier = ((c−l)−(h−c))/(h−l), 0 when h=l; CMF = Σ(MFM×vol)/Σvol over 20 bars. MFI uses typical price (h+l+c)/3 and raw flow = typical × volume, classified by the change in typical price; MFI = 100 − 100/(1 + pos/neg).

Known gap: the MFI and CMF rules use volume. Volume in the candle store must be validated (adjusted for splits) before these results mean anything.
