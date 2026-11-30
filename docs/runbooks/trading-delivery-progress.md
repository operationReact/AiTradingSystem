# Trading Delivery Control Center

## Source of truth

The existing Notion Intraday delivery board (50 tickets) and the shared/Swing/F&O board (30 tickets) define the initial 80 stable IDs. V147 imports the exact IDs, names, phase, dependencies, Notion page references, and concise acceptance criteria. The full ticket criteria remain in the Notion task page. Add new scope through a versioned migration and reconcile both plans; do not change a past migration.

- [Control center](https://app.notion.com/p/42736a828cb681a2a44bfa3c01c4741c)
- [Intraday plan](https://app.notion.com/p/42736a828cb6810c8a8bc5520ac6f530)
- [Swing plan](https://app.notion.com/p/42736a828cb681fd9b6ed65da24d91c7)
- [F&O plan](https://app.notion.com/p/42736a828cb681998f56fc8ed8d9a48d)
- [Shared/Swing/F&O tickets](https://app.notion.com/p/42736a828cb681fc945cf6e6c076e3b3)

## Runtime

More → Trading Progress, or desktop rail. Four tabs, Intraday default. Refresh at 30 seconds and on demand. The exact configured owner CUSTOMER JWT and active identity are required for GET /api/customer/mind/v1/delivery-progress; no public status write. AccountApiOnlyFilter and both account proxy source copies allow only the exact GET route. **The deployed account gateway must be updated through its approved release workflow** in addition to the backend/web release. Do not assume repository allowlist changes are deployed.

PostgreSQL owns delivery evidence. Ticket acceptance counts use latest append-only receipts and resolved dependencies. A prerequisite that is reopened or subsequently reaccepted invalidates dependent old acceptance until reviewed again. A prerequisite accepted after a dependent's REVIEW receipt also requires a fresh dependent review before VERIFIED; a current prerequisite alone does not validate an older review. Shared work is counted once. Review receipts are authorized operator attestations, not automatic independent validation of linked artifacts. They never confer trading authority. A verified ticket may represent completion of an evaluation even if the research result is FAIL or BLOCKED; the independent certification outcome remains separate.

A first automatic source observation reads the existing owner_private_intraday_history_window committed checkpoint rows grouped by status for the exact owner. This is not session coverage or a certified-strategy count. No observation is inferred for unconnected Swing/F&O adapters.

## Evidence ingress (private operator service only)

POST /api/operator/trading-delivery/tickets/{ticketId}/evidence, ROLE_ADMIN or ROLE_OPERATOR, with existing server-side authentication. Never copy or embed operator credentials into the Flutter client, source control, or chat.

JSON contract:
- receiptKey: UUID, idempotent replay returns the original receipt; changing its content conflicts.
- expectedSequence: latest receipt sequence (0 for backlog).
- definitionVersion: current ticket definition version.
- state: IN_PROGRESS, BLOCKED, REVIEW, VERIFIED, REOPENED.
- receiptKind: CI, DATA, RUNTIME, REVIEW.
- evidenceRef: exact repository PR/CI/commit URL, RUN or SSM UUID, or DATASET sha256.
- revision: exact 40-character lowercase Git SHA.
- reasonCode: bounded uppercase code; no secrets, raw account or market values.

Attach actual source evidence before REVIEW; only a same-revision REVIEW may transition to VERIFIED by a reviewer, and dependencies must be accepted. Record the reviewed result and evidence reference. Writes serialize, are optimistic-concurrency checked, and append receipts. Do not seed artificial acceptance or use a test fixture as production evidence. Evidence writes have no trading APIs.

## Remaining integration tickets (do not mark complete from this PR)

SH-04: connect existing ingestion, genuine backtest/certification, Mind runtime, PAPER, broker readiness and release producers to versioned receipt ingress; verify the evidence references against the actual source records and independently reviewed outcomes. Connect swing and F&O source metrics, preserving their own source scopes. SH-05: reconcile Notion ticket statuses from persisted runtime receipts using stable ID and actual evidence, without introducing two authoritative status stores. SH-06: deploy guarded backend/web and exact API edge; verify DB migration, actual owner GET, mobile builds/device behavior, recovery and rollback. Add individual swing strategy tasks after scope freeze and F&O per-STR-170–212 evidence records; do not equate the 12 F&O phases with 43 strategy certifications.
