# LIVE intraday equity operator schema reconciliation

Applies to any database where the operator tables from `V141__live_equity_operator_controls.sql`
(`live_equity_hosting_attestation`, `live_equity_order_operator_resolution`, and the
`operator_reference` column on `customer_live_equity_risk_policy`) exist but the Flyway history
has no row for version 141. That state makes the default Flyway validation fail with
`Detected resolved migration not applied to database: 141`.

`V143__reconcile_live_equity_operator_schema.sql` is additive and non-destructive. It checks that
every required column exists with V141's type, length and nullability, adds missing named
constraints and indexes, and raises a named error on any incompatible definition. It never
changes or deletes rows.

## Procedure (operator-run, read-only checks first)

1. Confirm the database is at Flyway version 142 with no failed rows:
   `SELECT max(version::int) FROM flyway_schema_history WHERE version ~ '^[0-9]+$' AND success;`
   and `SELECT count(*) FROM flyway_schema_history WHERE success = false;` returns `0`.
2. Run the V143 checks against the live database, inside one transaction that is rolled back if
   anything is unexpected. Any `LIVE equity operator schema incompatible` error stops the procedure;
   do not continue. Do not hand-edit the tables.
3. Only if step 2 passes, record the V141 history row with the checksum Flyway computes for the
   released V141 file (`-1830679876`, verified on a clean database built from `main`):

   ```sql
   INSERT INTO flyway_schema_history
     (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)
   SELECT COALESCE(MAX(installed_rank), 0) + 1, '141', 'live equity operator controls', 'SQL',
          'V141__live_equity_operator_controls.sql', -1830679876, '<operator>', 0, true
     FROM flyway_schema_history;
   ```

4. Start the release backend. Flyway then applies V143 (idempotent, no-op when step 2 passed).
   Verify `flyway_schema_history` shows 141 and 143 with `success = true`.

## Verified locally (PostgreSQL 16, Flyway 12.4.0)

| Scenario | Result |
|---|---|
| Clean database, full `main` migrations through 142 | Passes (140 applied through V143 with the release). |
| Out-of-band V141 objects, no history row, default validation | Fails: `Detected resolved migration not applied to database: 141`. This is why step 3 is required. |
| Repaired path: V143 checks, V141 row recorded, migrate | Passes. Existing attestation row preserved. |
| Incompatible `broker` column (`varchar(20)`) | Fails with `LIVE equity operator schema incompatible: ... length=20, expected ... length=12`. |
| Missing `ix_hosting_attestation_active` index | Recreated by V143. |

Production has not been checked against this procedure from this change. Production access was
unavailable when this runbook was written, so every production step above is still unverified.
