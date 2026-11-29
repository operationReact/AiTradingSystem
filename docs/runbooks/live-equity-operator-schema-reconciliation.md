# LIVE intraday equity operator schema reconciliation

Scope: the LIVE intraday cash-equity operator schema from `V141__live_equity_operator_controls.sql`
(`live_equity_hosting_attestation`, `live_equity_order_operator_resolution`, and the
`operator_reference` column on `customer_live_equity_risk_policy`) and its reconciliation in
`V143__reconcile_live_equity_operator_schema.sql`.

## Production state (verified read-only)

- Flyway history on `aitradingsystem-paper-postgres-1` (database `aitrading`, the database the
  running backend uses through `jdbc:postgresql://postgres:5432/aitrading`): 139 rows, ranks 1 to 139
  contiguous, all `success = true`. Version 141 is recorded at rank 138 with checksum `-1830679876`,
  which equals the checksum of main's V141 file.
- The backend (`aitradingsystem-paper-backend-arm64:d241323d684de068c17e3b909ffece42e02fefd7`)
  validated 139 migrations and reported `Schema "public" is up to date` at startup.
- The operator schema matches V141 exactly. A normalized inventory of columns (type, length,
  nullability, default), constraints and indexes for the four live-equity tables hashes to the same
  value as a clean database built from main (`7fe96710…`, 93 lines).
- Row counts: hosting attestations 0, operator resolutions 0, risk policies 0, live orders 0.

No history row is missing, so no Flyway history correction is needed or performed. An earlier note
in this runbook recommended inserting a version 141 row. That was based on an incomplete query of
the history table and would have created a duplicate version. It has been removed.

## Migration behaviour

`V143` is additive and non-destructive. It:

1. Checks every required column's type, length and nullability against V141. A mismatch stops
   the migration with `LIVE equity operator schema incompatible: <table>.<column> ...`.
2. Restores missing column defaults (`attested_at`, `resolved_at` = `now()`; `operator_reference` =
   `'UNATTRIBUTED'`). A default that exists but differs is reported and not overwritten.
3. Restores missing primary keys (`live_equity_hosting_attestation(id)`,
   `live_equity_order_operator_resolution(order_id)`, `customer_live_equity_risk_policy(user_id)`)
   and foreign keys (resolution to `customer_live_equity_order(id)`, risk policy to `app_user(id)`).
4. Restores missing named CHECK constraints from V141. An added CHECK is validated against existing
   rows; a violating row fails the migration and leaves the data unchanged.
5. Creates `ix_hosting_attestation_active` if missing.

On production, every step is a no-op: the schema matches V141, so V143 only records itself in
Flyway history on the next release.

## Verified locally (PostgreSQL 16.15, Flyway 12.4.0)

| Scenario | Result |
|---|---|
| Fresh database, full main migrations through V143 | Passes; 140 migrations applied. |
| Database at V142 (production-identical schema), with an attestation row | Passes; V143 applied; row hash identical before and after. |
| Incompatible `broker` column (`varchar(20)` instead of 12) | Fails: `LIVE equity operator schema incompatible: ... length=20, expected ... length=12`. No data changed. |
| Dropped index, window CHECK, `attested_at` default, resolution FK and risk-policy PK | Passes; all five restored. |
| Restored window CHECK against a row that violates it (expires 200 days out) | Fails: `check constraint "ck_hosting_attestation_window" ... is violated by some row`. Row unchanged. |

## If a database ever has V141 objects without a history row

Do not insert history rows by hand. Stop, take a backup, and record the state with
`flyway info`, the inventory query above and the backend startup log. Flyway's default validation
rejects a resolved migration that is not applied (`Detected resolved migration not applied to
database: 141`). Resolve it with the supported Flyway mechanism for that exact state, reviewed
before running, and never by editing an applied checksum.
