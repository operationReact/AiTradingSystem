# Angel One owner-only historical index display evidence (2026-12-20)

Scope: private MintTick owner dashboard, completed-session NSE/BSE index candles, derived close and change, in-memory display for the authenticated configured broker-account owner. No other customer, public API, redistribution, model training, model inference, or raw retention is authorized by this receipt.

Reviewed provider evidence:
- https://smartapi.angelone.in/smartapi/forum/topic/5733/use-of-static-api/5 — SmartAPI moderator response dated 2026-11-13 permits private personal applications; static IP remains required; redistribution is prohibited.
- https://smartapi.angelone.in/docs/MarketData — official historical API documentation includes NSE/BSE index candles and ONE_DAY interval.

Owner authorization: on 2026-12-20 the MintTick owner explicitly requested enabling the necessary permissions for their personal application. This is a narrow internal authorization based on the public provider guidance, not a signed or account-specific licence. Applicable account terms and static-IP restrictions remain in force. Revoke if those terms or the private-owner usage change.

Implementation: scoped domain historical_index_owner_display, END_USER_DISPLAY only. The configured owner's active customer JWT is checked before merging daily close rows into the overview response. No fallback to another customer's identity or a public display route. The cache uses the existing broker session and only two completed sessions; no database persistence of candle payloads. No order authorization.
