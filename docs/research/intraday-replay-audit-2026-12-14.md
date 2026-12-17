# Intraday replay audit — 2026-12-14

Scope: owner-private preliminary V168 cohort, 99 stocks, 75 distinct strategy IDs / 100 strategy-direction combinations per stock, 80 sessions (2026-04-07 to 2026-07-31), 60 development and 20 holdout. SHREECEM-EQ awaits complete data. Fees and adverse slippage each 5 bps per side. No certification.

## Observed persisted holdout findings

- 9,900 evaluations; 107,153 signals; 106,467 hypothetical trades.
- 1,579 positive gross (after slippage, before fees); 796 of those lost profitability after fees; 783 net-positive.
- 6,453 traded evaluations non-positive even before fees; 1,868 no trades.
- 0 aggregate gross-minus-fee/net arithmetic mismatches in persisted holdout rows.
- 69 profitable in both splits; 2 also meet minimum 30 development / 10 holdout trades. Neither establishes robust profitability. Do not tune against the already inspected holdout.
- These are evaluation counts, not independent observations or portfolio returns.

## Code review findings

The replay supplies preceding completed candles only, enters at next observed open with adverse slippage, rejects entry gaps beyond bracket, uses adverse-first ambiguous intrabar ordering, charges both-side turnover fees, and squares off at the observed cutoff open. Existing synthetic fixtures cover these paths. These are conservative candle assumptions, not proof of real fills or independent financial validation.

Observed design limitations: per-share absolute rankings do not normalize risk or capital across instruments; indicators use session-local history; the 80-session split lacks walk-forward and corporate-action attestation; a fixed fee/slippage approximation does not model broker order-size fees, taxes, spread, liquidity or market impact independently. Gross already includes slippage. Do not silently change the baseline or lower costs to manufacture profitability.

Initial code change: independently reconcile trade net, aggregate gross/fees/net and signal/skip count before accepting metrics; fail closed on mismatch. Preserve all existing strategy rules and cost assumptions. Added positive and negative regression fixtures. Existing persisted results unchanged.

## Reproducible read-only analysis

```sql
WITH e AS (
 SELECT (j->'holdout'->>'trades')::int AS trades,
        (j->'holdout'->>'grossPnlPerShare')::numeric AS gross,
        (j->'holdout'->>'feesPerShare')::numeric AS fees,
        (j->'holdout'->>'netPnlPerShare')::numeric AS net
 FROM mind_history_ingestion_replay
 CROSS JOIN LATERAL jsonb_array_elements(result_json->'evaluations') j
 WHERE state='COMPLETE_UNCERTIFIED'
)
SELECT count(*) AS evaluations,
 count(*) FILTER (WHERE gross>0) AS positive_before_fees,
 count(*) FILTER (WHERE gross>0 AND net<=0) AS fee_erased,
 count(*) FILTER (WHERE gross<=0 AND trades>0) AS nonpositive_before_fees,
 count(*) FILTER (WHERE gross-fees<>net) AS accounting_mismatch
FROM e;
```

## Next research gates

1. Independent indicator/entry/exit fixtures and exact catalogue mapping review for all 75 IDs. Record unsupported assumptions and direction-specific outcomes.
2. Preserve baseline; add normalized per-trade returns, turnover and exit-reason diagnostics; independent execution-cost scenarios including zero-fee counterfactual, without tuning on holdout.
3. Define causal market regimes from past data only and pre-register evaluation rules. Verify warm-up scope and historical identity/corporate actions.
4. Walk-forward chronological development and untouched evaluation windows. Ensure data coverage and recover missing historical CAS sessions with attestation; no fabricated bars.
5. Require positive cost-adjusted out-of-sample performance, sufficient trades, risk-adjusted measures, drawdown, stability and multiplicity-aware evaluation before considering certification. No live execution authority.
