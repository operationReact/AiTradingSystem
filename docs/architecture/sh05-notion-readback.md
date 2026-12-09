# SH-05 — Row-level Notion projection readback

The mirror now considers a ticket SYNCED only after GET returns the correct active page UUID, stable ticket ID, writable property schema, canonical status, and exact canonical evidence string. A PATCH acknowledgement alone is insufficient. On drift the existing worker repairs only its Status/Evidence properties and re-reads them; a mismatch retries and identity/schema mismatch blocks. Existing 429 cooldown remains in force for all provider requests.

The v6 projection hash invalidates pre-readback acknowledgements. The read-only parity audit compares every receipt-bearing current canonical ticket with its own persisted v6 hash, successful readback timestamp and status. Old, failed, future, stale, or changed rows cannot count. Aggregate matched/expected/pending counts are projected in SH-05, with NOT_CONNECTED when the integration is disabled. No new migration or public route. No operator receipt or trading permission is generated.

Acceptance requires deployed current v6 readbacks for every receipt-bearing production ticket, exact revision, and independent operator review. A CI fixture is not production parity. PostgreSQL remains authoritative and no Notion status is imported.
