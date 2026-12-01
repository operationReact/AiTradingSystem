# P00-02 engineering inventory — v1

Source revision: `8145690ff11a1343b114b6da80db5bd0a0a76d6c`. The canonical [Intraday plan](https://app.notion.com/p/42736a828cb6810c8a8bc5520ac6f530) scopes cash-equity intraday and names six price codes plus NEWS_IMPACT_V1. This is a reproducible planning inventory, not a final scope freeze or approval. The existing classification proposal stays unchanged.

The new TSV joins all 232 unique catalogue IDs to the committed capability manifest, preserving horizon hints, market-data requirements, implementation status, exact/variant mapping and runtime. Direction is explicitly unresolved per catalogue entry; do not copy a scanner variant's direction to an unmapped strategy. Source identities must match, and a missing implementation cannot become an exact mapping. Stable P03-07/STR-nnn work keys are candidate implementation tasks, not new official delivery-ticket IDs; the 50-ticket registry is unchanged.

| Engineering disposition | Count |
|---|---:|
| VARIANT_NEEDS_EXACT_RULE | 4 |
| IMPLEMENTATION_REQUIRED | 92 |
| EXACT_MAPPING_NEEDS_EVALUATION | 2 |
| NOT_INTRADAY | 97 |
| INTRADAY_HORIZON_BUT_DATA_BLOCKED | 32 |
| RISK_GATE_NOT_ENTRY_STRATEGY | 5 |

The 103 OHLCV-compatible proposed entries include 92 unmapped entries, four variant mappings, two exact Java mappings requiring actual evaluation, and five risk-gate controls rather than entry signals. Thus 103 must not be advertised as 103 executable strategies. The 32 data-blocked entries and 97 non-intraday entries retain their existing provisional classifications. The two exact mappings do not establish historical certification. NEWS_IMPACT_V1 is a separate named runtime code in the canonical plan; no exact catalogue name mapping is supplied by the manifest. Do not invent one.

Reproduce: `python3 scripts/intraday/build_engineering_inventory.py` and `python3 scripts/intraday/build_engineering_inventory.py --check`. The check detects snapshot drift. Remaining P00-02 work: authoritative per-entry horizons/directions and precise rules, mapping reconciliation for the named seven codes, final scope freeze and formal ticket creation for eligible additional strategies. No risk configuration or execution changes.
