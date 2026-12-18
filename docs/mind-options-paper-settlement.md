# Mind NIFTY option PAPER basket settlement

The basket simulator uses live bid/ask for entry and ordinary exit. At expiry, never substitute the last option quote or a daily NIFTY candle for settlement. NSE Clearing circular NCL/CMPT/77603 (25 November 2026) describes the underlying-price column in the FOSett_prce_DDMMYYYY.csv settlement report: https://nsearchives.nseindia.com/content/circulars/CMPT77603.pdf.

After the expiry session ends, an authorized operator can attest the NIFTY underlying settlement price from the expiry-day clearing report:

`POST /api/operator/mind/options/settlements`

JSON: expiry (YYYY-MM-DD), underlyingPrice (positive exact decimal), sourceFile (FOSett_prce_DDMMYYYY.csv matching expiry), sourceSha256 (SHA-256 of source report, lowercase hex). The operator must retain and verify the actual report and underlying row before attesting. This is not an automatic source downloader; the endpoint records operator evidence, not proof of independent exchange authentication. An identical attestation is idempotent; conflicting evidence requires reconciliation, not overwrite.

Enabled PAPER workers resolve expired baskets automatically once the matching attestation exists, including outside market hours. Each leg uses signed intrinsic value, zero is permitted, and no quote timestamps are fabricated. Wallet and leg accounting are checked again by the existing reconciliation audit. Exit fee is the existing virtual fee estimate on nonzero intrinsic, not an exact exercise/STT charge; results are experimental.

The Flutter cycle history shows the settlement reason and leg exit values through the existing response shape. No frontend changes are needed for this addition. Platform runtime and real-market results remain unverified. There are no LIVE order changes.

## Parallel strategy experiments

Each eligible strategy can hold its own basket within a PAPER room (one open basket per strategy, one fill mutation per leased cycle). Candidates rotate on a 20-second slot, skip duplicate signals and existing same-strategy exposure, and use independent live quotes. Existing baskets are evaluated for exits first. New entries retain the 10% initial capital per-basket risk limit and an aggregate 50% initial capital limit for estimated expiry-risk locks. These are experimental allocation limits, not broker margin or proof of profitability. If any open basket's valuation is unavailable, the worker continues defensive exits but does not increase exposure.
