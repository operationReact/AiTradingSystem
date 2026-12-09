# SH-04: F&O original-source observation adapter

This change connects the actual persisted source readers for STR-203 through STR-212 to FO-02 in the shared delivery observation projection. The readers enforce exact strategy scope, unique current envelope, source rights at first-known time, retention, valid-until and recomputed canonical JSONB digest. The projection counts only exact non-future proofs, reports missing and unavailable separately, stores no raw payload or source IDs, and does not call a broker. STR-176 already has a separate historical custody projection. The ten-strategy denominator is deliberately not 43.

The adapter is an observation, not an independent historical economic evaluation, OOS certification, review, acceptance, or trade permission. FO-05, SW-03 and LT-04 remain NOT_CONNECTED until real independent horizon-specific evaluation sources exist. No database migration or production status change. Exact CI and runtime evidence required before acceptance.
