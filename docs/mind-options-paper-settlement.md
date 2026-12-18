# Mind NIFTY option PAPER basket settlement

The basket simulator uses live bid/ask for entry and ordinary exit. At expiry, never substitute the last option quote or a daily NIFTY candle for settlement. NSE Clearing circular NCL/CMPT/77603 (25 November 2026) describes the underlying-price column in the FOSett_prce_DDMMYYYY.csv settlement report: https://nsearchives.nseindia.com/content/circulars/CMPT77603.pdf.

After the expiry session ends, an authorized operator can attest the NIFTY underlying settlement price from the expiry-day clearing report:

`POST /api/operator/mind/options/settlements`

JSON: expiry (YYYY-MM-DD), underlyingPrice (positive exact decimal), sourceFile (FOSett_prce_DDMMYYYY.csv matching expiry), sourceSha256 (SHA-256 of source report, lowercase hex). The operator must retain and verify the actual report and underlying row before attesting. This is not an automatic source downloader; the endpoint records operator evidence, not proof of independent exchange authentication. An identical attestation is idempotent; conflicting evidence requires reconciliation, not overwrite.

Enabled PAPER workers resolve expired baskets automatically once the matching attestation exists, including outside market hours. Each leg uses signed intrinsic value, zero is permitted, and no quote timestamps are fabricated. Wallet and leg accounting are checked again by the existing reconciliation audit. Exit fee is the existing virtual fee estimate on nonzero intrinsic, not an exact exercise/STT charge; results are experimental.

The Flutter cycle history shows the settlement reason and leg exit values through the existing response shape. No frontend changes are needed for this addition. Platform runtime and real-market results remain unverified. There are no LIVE order changes.

## Parallel strategy experiments

Each eligible strategy can hold its own basket within a PAPER room (one open basket per strategy, one fill mutation per leased cycle). Candidates rotate on a 20-second slot, skip duplicate signals and existing same-strategy exposure, and use independent live quotes. Existing baskets are evaluated for exits first. New entries retain the 10% initial capital per-basket risk limit and an aggregate 50% initial capital limit for estimated expiry-risk locks. These are experimental allocation limits, not broker margin or proof of profitability. If any open basket's valuation is unavailable, the worker continues defensive exits but does not increase exposure.

## Margin-sensitive PAPER structures

Short straddle (STR-194), short strangle (STR-195), calendar (STR-199), call diagonal (STR-200), and experimental put diagonal share the quote/lease-controlled basket engine. Set APP_MIND_FNO_MARGIN_PAPER_ENABLED=true to permit these experiments. They require the customer's linked Upstox session for the official read-only basket margin calculation, https://upstox.com/developer/api-documentation/margin/. The engine locks the larger returned margin with a 25% buffer, entry debit and estimated fees; it does not use actual broker funds or dispatch broker orders. Margin-sensitive structures may use up to the existing 50% aggregate lock budget. Stop/target and capital-depletion liquidation are attempted against current executable quotes; loss beyond cash is retained as virtual debt, halting new entries. Debt is not an actual debt to a broker.

Each leg has its own actual listed expiry. Cross-expiry structures are closed together by the near expiry cutoff (not rolled); if the near leg expires before an executable far-leg close, each expired leg uses its own clearing receipt and an unexpired leg uses a real bid/ask. If any required receipt or executable quote is missing, no fabricated or partial combined close is booked. Combined booking can therefore be delayed beyond near expiry; this is not a broker's real settlement ledger or a guarantee of liquidation.

## Automated clearing import

APP_MIND_FNO_SETTLEMENT_DOWNLOAD_ENABLED=true opts in to periodic fixed-host NSE archive retrieval for missing open-basket expiry evidence. The report name is FOSett_prce_DDMMYYYY.csv. NSE's historical post-trade specifications describe its five columns (https://archives.nseindia.com/content/press/EOD_FAO.pdf, section 8.1.6); the November 2026 circular describes the option underlying settlement field. Exact expiry-day NIFTY OPTIDX rows are required; ambiguous/missing or changed schemas are rejected. Receipt includes SHA-256 and source kind. Operator attestation remains available and is never overwritten. Actual archive network response/format and rights must be verified before opting in; this workspace could not retrieve the sample report.

The risk-sensitive structures require genuinely fresh quote and margin data. A code path is not evidence of any successful live-market virtual entry or exit. No LIVE functionality is enabled.
