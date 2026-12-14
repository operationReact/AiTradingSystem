# Intraday 75-strategy consolidated reference audit

Scope: the 75 distinct candle-only strategies registered by IntradayDirectionalResearchScanner, comprising 100 supported strategy-direction pairs. Unsupported/external-data strategies and exit-only controls are not silently added to this denominator.

The consolidated JUnit reference audit requires an exact, nonduplicated match between the registry and the reference case set. It dispatches every positive case through the production research scanner and verifies fixed reference entry, invalidation and target prices, supported direction, instrument identity, completed-candle timestamp and deterministic repetition. Existing evaluator-specific tests remain active and cover negative and boundary fixtures. Prior numerical reference suites from PRs #2454, #2455 and #2456 remain active.

Reference cases reuse the existing authored synthetic test fixtures, rather than generating expected values using the evaluator. Missing fixed price expectations were supplied for Supertrend, ADX, Parabolic SAR, Donchian Trend, Opening Range Breakout and RSI Reversal. Reflected short cases use independently specified reflected price expectations from their corresponding long fixtures.

This is a reference-output regression audit, not a proof of every internal formula over all inputs. It does not measure real historical net returns, execute backtests, validate liquidity/fees/slippage under market conditions, grant live eligibility, or change the runtime evaluator. Do not report a passing CI or a certification result until its actual evidence is available. All 75 strategies remain subject to the existing research/certification gates.
