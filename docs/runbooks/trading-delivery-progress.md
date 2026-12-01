# Trading Delivery Control Center

## Source of truth

The three existing Notion delivery boards define 93 stable IDs: Intraday (50), shared/Swing/F&O (30), and long-term/room compatibility (13). V147 imports the exact IDs, names, phase, dependencies, Notion page references, and concise acceptance criteria. The full ticket criteria remain in the Notion task page. Add new scope through a versioned migration and reconcile both plans; do not change a past migration.

- [Control center](https://app.notion.com/p/42736a828cb681a2a44bfa3c01c4741c)
- [Intraday plan](https://app.notion.com/p/42736a828cb6810c8a8bc5520ac6f530)
- [Swing plan](https://app.notion.com/p/42736a828cb681fd9b6ed65da24d91c7)
- [F&O plan](https://app.notion.com/p/42736a828cb681998f56fc8ed8d9a48d)
- [Shared/Swing/F&O tickets](https://app.notion.com/p/42736a828cb681fc945cf6e6c076e3b3)
- [Long-term/room compatibility tickets](https://app.notion.com/p/42736a828cb681929e72dd152bd6c2ff)

Registry source audit (30 November 2026, dev at 7a47d927b0e5cad0a0c5f8713b1c25104da1377c): all 93 active rows returned by the three unfiltered Notion views matched V147 stable IDs, titles (after Markdown escaping normalization), programs, page references and dependency sets. 162 dependency edges, no dangling references, cycles or duplicate IDs. This is source-definition evidence, not a production acceptance receipt.

## Runtime

More → Trading Progress, or desktop rail. Five tabs, Intraday default. Refresh at 30 seconds and on demand. The exact configured owner CUSTOMER JWT and active identity are required for GET /api/customer/mind/v1/delivery-progress; no public status write. AccountApiOnlyFilter and both account proxy source copies allow only the exact GET route. **The deployed account gateway must be updated through its approved release workflow** in addition to the backend/web release. Do not assume repository allowlist changes are deployed.

PostgreSQL owns delivery evidence. Ticket acceptance counts use latest append-only receipts and resolved dependencies. A prerequisite that is reopened or subsequently reaccepted invalidates dependent old acceptance until reviewed again. A prerequisite accepted after a dependent's REVIEW receipt also requires a fresh dependent review before VERIFIED; a current prerequisite alone does not validate an older review. Shared work is counted once. Review receipts are authorized operator attestations, not automatic independent validation of linked artifacts. They never confer trading authority. A verified ticket may represent completion of an evaluation even if the research result is FAIL or BLOCKED; the independent certification outcome remains separate.

The observation worker reads committed owner-private history and candle counts, shared daily backfill/replay ledgers, F&O source/preparation counts, owner-scoped PAPER and room counts. For P02-06, it also counts persisted certification jobs and items, then revalidates registry PASS candidates against both persisted backtest and walk-forward run IDs, strategy/policy/dataset identity, costs, and all folds. It records observed, no-evidence, validated-pair, and rejected-pair counts only; it never grants certification or trading readiness. Separate independent certification adapters for SW-03, FO-05, and LT-04 remain NOT_CONNECTED.

The optional Notion status mirror checks the remote page UUID, active page state and exact Ticket rich-text ID before sending a PATCH of Status and Evidence. Mismatches are blocked without a write. It never treats remote Notion status as delivery acceptance. The identity-versioned projection hash also forces older synced records to be checked again. Runtime access and receipt reconciliation still require independent verification.

V151 adds a durable integration-wide Retry-After cooldown. A 429 on identity GET or projection PATCH stops the batch and persists the provider delay (delta seconds or HTTP date, bounded to one day; malformed/past headers use five minutes). A new worker checks the same PostgreSQL cooldown before making another request. Per-ticket retry state and synchronized projection hashes continue to prevent duplicate writes after restart. This does not enable synchronization or configure a token.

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

## Engineering completion (separate from formal verification)

The owner requests implementation progress independent of the later acceptance decision. An authorized engineering evidence attestation uses the existing private receipt contract: state IN_PROGRESS, receiptKind CI/DATA/RUNTIME, and reserved reasonCode IMPLEMENTATION_COMPLETED. The evidence must identify the actual completed scope and exact revision; a partial implementation, successful build alone, or generic activity receipt does not qualify. The endpoint, role checks, optimistic concurrency, append-only history and review requirements are unchanged. No new public write path is introduced.

The owner snapshot exposes additive ticket fields implementationCompleted and completionReceipt, and completed totals for phases/programs. Existing VERIFIED receipts also count as implementation completed for their current definition, even when dependency re-review is pending. Explicit completion is invalidated by a later blocker, reopening, definition change or revision change; same-revision REVIEW retains it. A completion marker may not replace REVIEW or VERIFIED. Older clients still receive the original status vocabulary and counters. New Flutter clients show Completed / total first, Verified separately, and evidence recorded as an independent metric. Completion never satisfies formal prerequisite acceptance or grants strategy certification or trading authority.

Notion boards currently use Backlog, In progress, Blocked, Review, Verified. Preserve that status schema and include the implementation-completed distinction in the mirrored Evidence field rather than manufacturing a Verified state. No historical completion is backfilled automatically; each item needs actual engineering evidence.

## Automatic first source receipts

Every 120 seconds, the source receipt worker (only with a valid APP_BUILD_REVISION) checks committed shared NSE daily backfill runs with a successful non-empty checkpoint and a matching stored candle, and completed market-candle intraday replays with recorded cutoff, positive candle counts and explicit square-off. It records the first source-backed IN_PROGRESS / DATA receipt for SW-01 or P02-05, referencing the actual persisted RUN UUID. The revision is the observing deployment's SHA, not a claim about the original run's build. The same DB lock and service used by operator writes prevent races and duplicate receipts. Existing manual, reviewed, blocked or reopened receipts always take precedence. No automatic REVIEW or VERIFIED, no private run identifiers, no order authority. Runtime observation counts still remain separate from certification. Shared tab also shows registry counts, receipt coverage, source-run receipts and Notion mirror outcome counts.

A completed shared MARKET_CANDLE intraday certification job with actual attempted items, only terminal item dispositions and coherent persisted source clocks can emit the first P02-03 lifecycle observation using adapter version `shared-certification-job-v1`. BLOCKED or FAILED items remain lifecycle evidence, not a successful evaluation, implementation-completion marker or certification. Owner-private job IDs are excluded from this shared receipt path because the job ledger has no explicit owner column. Existing operator receipts take precedence.

The F&O data adapter projects the existing STR-176 source reader's rights-joined as-of eligible rows and potential seven-session windows separately from retained custody rows. Its fixed candidate date/expiry scope, model-inference rights, verified trading calendar, retention and first-known clock checks are reused without duplicating SQL. These metrics are potential input evidence only; independent FO-05 strategy certification remains disconnected.

## Remaining integration tickets (do not mark complete from this PR)

### Shared closure checkpoint — 30 November 2026

Rechecked all three active Notion views against the registry on dev `8fffd329a17eb1457f08dd829f0e047918bf124a`: 93 unique IDs, normalized titles, programs, page IDs and dependency sets match; 162 edges; no dangling references or cycles. Full acceptance page content was not revalidated by that structural comparison.

Read-only host inspection `aad7ce64-73db-4b90-aeab-b7a03887271b` confirmed backend image `f9a02dc7f61e3b29c5e44e570c663cf5f53d569c` and health 200. Database inspection `47e4cf38-b1ce-4f1b-9233-88da2239f4d6` confirmed V149, zero delivery receipts, 39 observations and zero Notion mirror rows. Seven persisted rooms span six combinations, including two ALL legacy PAPER rooms. These inspections do not establish authenticated owner API or device acceptance.

The source adapter now preserves each emitted source UUID and original database timestamp in append-only `trading_delivery_source_provenance` (V150), separately from receipt ingestion time. It also recognizes shared daily-interval replays (not overnight certification), and dataset coverage only with a matching verified checkpoint and immutable manifest from an EXTERNAL provider. The adapter can record its first observed integration activity against SH-04 as IN_PROGRESS. Existing receipts still take precedence. No automatic review or verification. Dataset provenance does not grant current usage rights.

The room workspace passes UNSUPPORTED for unknown/long-term F&O horizons instead of silently using POSITIONAL. Panels block new BUY actions for that horizon while retaining history and existing server-authorized sell-to-close behavior. Notion observations explicitly show NOT_CONNECTED when mirror configuration is absent, independently from zero sync outcomes.

Checklist still requiring evidence:
- [ ] SH-01 formal registry review and authorized receipt.
- [ ] SH-02 transaction/concurrency/restart production acceptance.
- [ ] SH-03 authenticated gateway and Android/iOS/Web runtime journeys.
- [ ] SH-04 independent certification, owner-private Mind/news/PAPER/broker readiness and GitHub/AWS source adapters; positive dataset custody integration test; production reconciliation.
- [ ] SH-05 configured mirror, recovery, throttling and invalid-page runtime acceptance.
- [ ] SH-06 exact-SHA release, recovery/rollback and cross-platform acceptance.
- [ ] RM-01 latest owner-scoped 24-cell production inventory.
- [ ] RM-02 full product mapping and preserved exit runtime journeys.
- [ ] RM-03 concurrent lifecycle and cross-room isolation acceptance.

SH-04: connect existing ingestion, genuine backtest/certification, Mind runtime, PAPER, broker readiness and release producers to versioned receipt ingress; verify the evidence references against the actual source records and independently reviewed outcomes. Connect swing and F&O source metrics, preserving their own source scopes. SH-05: reconcile Notion ticket statuses from persisted runtime receipts using stable ID and actual evidence, without introducing two authoritative status stores. SH-06: deploy guarded backend/web and exact API edge; verify DB migration, actual owner GET, mobile builds/device behavior, recovery and rollback. Add individual swing strategy tasks after scope freeze and F&O per-STR-170–212 evidence records; do not equate the 12 F&O phases with 43 strategy certifications.

## Room inventory (RM-01 / RM-02)

Configured-owner source reconciliation additionally reads actual PAPER Mind decision rows and cash-equity fill rows, scoped through matching room/user/mode/focus. A decision never counts as a fill. Original producer revision, when recorded by the producer, is retained separately in V152. Opaque source UUIDs and clocks are copied; prices, balances, broker credentials and source content are not. Rights-valid, fingerprinted Gemini response records can record analysis activity; active hosting attestations can record a broker-readiness prerequisite. Neither establishes independent strategy certification or LIVE readiness. Existing human receipts always win. Missing qualifying records leave tickets unchanged. These adapters do not invoke providers or orders.

V64 and V94 permit 3 scopes × 4 focus values × 2 modes = 24 persisted combinations. Current Flutter room creation exposes five explicit products in each mode: Equity intraday, swing and long-term; F&O intraday and positional. Classification for inventory only:

| Scope | Intraday | Swing | Long-term | Help me choose |
|---|---|---|---|---|
| EQUITY | Explicit | Explicit | Explicit | Ambiguous |
| FNO | Explicit | Explicit | Unsupported | Ambiguous |
| ALL | Legacy | Legacy | Legacy | Legacy/ambiguous |

Each cell applies to PAPER and LIVE; none asserts broker authorization. V94 preserved legacy PAPER rooms as ALL; never rewrite or delete their IDs. The owner-scoped observation captures all 24 cells, including zeroes, and reconciles them to total rooms, 10 explicit, 12 legacy/ambiguous and 2 unsupported combination types. Legacy/ambiguous classification takes precedence over unsupported for ALL/HELP_ME_CHOOSE. This is read-only inventory, not enforcement or RM-02/RM-03 acceptance. Remaining gaps: server creation accepts broader combinations than the new Flutter selector, legacy equity default and F&O horizon fallback require explicit product compatibility review; exit paths must remain accessible. Full lifecycle tests and production evidence are pending.

### Legacy PAPER F&O closing
The owner-scoped capability separates `paperConfigured` (new supported-horizon orders) from `closeOnlyConfigured` (unsupported legacy horizon with all existing PAPER/feed/display/usage-rights flags). Legacy reads can use licensed quotes; new BUY stays blocked server-side. Flutter accepts close-only SELL only with verified owned positions and fresh real quotes. Existing engine ownership, held-quantity, halt, rights and quote checks remain authoritative. No LIVE configuration changes.

### Exact-release GitHub source adapter
V153 records append-only provider metadata for merged PRs and successful CI/deployment workflow runs on the exact observing release SHA. A fixed GitHub HTTPS API origin is used without operator or GitHub credentials; redirects are rejected. If repository visibility/rate limits prevent public reads, the adapter reports unavailable rather than inferring evidence. PR merge SHA, repository/base identity, canonical URL, completed success, source clocks and run attempts are checked. Durable cooldown survives restart. Existing manual receipts are preserved while source rows accumulate separately. No source automatically reviews/verifies a ticket; a successful deployment workflow alone does not establish AWS runtime or SH-06 acceptance. Actual host verification remains separately required.
