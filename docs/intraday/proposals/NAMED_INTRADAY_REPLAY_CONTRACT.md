# Named intraday replay contract — source audit

Source baseline `fd3d24ae828f4f34cbfcbe5990856a5bcd36cfe1`. Seven runtime codes are named by the canonical intraday plan, distinct from the 232-entry design catalogue. No historical performance claim is made.

| Runtime code | Catalogue mapping | Implemented rule and warm-up | Direction |
|---|---|---|---|
| SMA_TREND_VOLUME_V1 | STR-001 variant | Configurable fast SMA above slow SMA; close above slow SMA; volume at least previous slow-period average; minimum slow+2 candles in legacy SMA engine | Long |
| OPENING_RANGE_BREAKOUT_V1 | STR-024 exact | Complete 09:15–09:30 range; close above range high and volume at least range mean; 15/interval opening candles plus breakout candle; descriptor minimum 4 | Long |
| VWAP_MOMENTUM_V1 | STR-011 variant, not anchored VWAP | Rolling 20-bar typical-price VWAP, distance at least 0.2%, volume at least window mean; minimum 20 | Long |
| MA_RECLAIM_V1 | STR-010 variant, not EMA | Previous close at/below prior 20-SMA, latest close above current 20-SMA and 5-SMA above 20-SMA; minimum 21 | Long |
| VOLUME_BREAKOUT_V1 | STR-025 variant | Close above prior 20-bar high; volume at least 1.5x prior mean; minimum 21 | Long |
| RSI_REVERSAL_V1 | STR-036 exact | Simple 14-period RSI moves from below 30 to at least 30 with rising close; minimum 16 | Long |
| NEWS_IMPACT_V1 | No exact catalogue mapping found | Current research scanner needs 64 candles and eligible point-in-time directional news; historical evaluator explicitly rejected | Positive/negative news direction, not proof of executable short orders |

Sources: scanner descriptors and strategy classes; SmaBacktestEngine; PaperBacktestService; NewsDrivenResearchScanService; committed Mind capability manifest. Five scanner strategies route through ScannerBacktestCatalog. Opening-range supports only 1/3/5-minute bars; the other four support 1/3/5/10/15/30-minute and hourly bars. Historical scanner dispatch must reject unsupported intervals before instrument or candle lookup and never persist a misleading run. This change adds that guard without changing signals or execution permissions.

Further gaps: legacy SMA replay can carry overnight, so it cannot be assumed equivalent to the common intraday no-carry engine. NEWS_IMPACT_V1 historical evaluation remains absent. Variants must not inherit exact catalogue certification. Final per-entry scope remains provisional.
