# P00-01 — Repository and deployed runtime baseline

Observed 2026-12-01 03:16:24 UTC (08:46:24 IST). Scope: Intraday delivery ticket P00-01, definition version 1. This is technical evidence for independent operator review, not an acceptance receipt.

## Canonical requirement

[Notion P00-01](https://app.notion.com/p/42736a828cb6813bba12e98212e06b27) requires a timestamped repository/runtime baseline, exact SHAs, migration versions, risk/dispatch flags, inventory of merged and open work including tracker #2125, relevant exact-head tests and negative cases, and an honest runtime/blocker record. No prerequisite tickets.

## Repository and release

| Item | Observed value |
|---|---|
| Integration branch dev | `74ac5ccfcf6204dc1e971cea688f5292aaa465a5` |
| Branch reconciliation | [#2218](https://github.com/operationReact/AiTradingSystem/pull/2218), merged preserving both histories |
| Production promotion | [#2219](https://github.com/operationReact/AiTradingSystem/pull/2219), merge `2d01a3166e27030c6542f0404d3c0c62299f7a22` |
| main at observation | `bbb651c4da298c1df12e75744edaf18b25506d45` |
| Release workflow | [46529647524](https://github.com/operationReact/AiTradingSystem/actions/runs/46529647524), completed successfully 2026-11-30 22:52:14 UTC |
| Exact promotion candidate CI | [checks for 74ac5cc](https://github.com/operationReact/AiTradingSystem/commit/74ac5ccfcf6204dc1e971cea688f5292aaa465a5/checks), 20/20 successful |

The candidate checks include both PostgreSQL backend suites (runner-local and Testcontainers), ARM64 Java/Flutter image build, Docker image build, vulnerability checks, P5 deterministic risk/concurrency and P6 replay/restart/rejection/accounting, and P7 expiry/retry/blocked-execution checks. These are exact-candidate CI, not device acceptance. The main release workflow separately built and deployed the exact release SHA.

## Read-only deployed runtime

SSM command `1ce72ad8-1e47-462c-8c7c-00f39a00806d`, completed successfully at 2026-12-01 03:16:24 UTC, in ap-south-1.

- Backend and Flutter Web container image tags both exactly `bbb651c4da298c1df12e75744edaf18b25506d45`.
- Backend readiness HTTP 200 (UP); Flutter Web HTTP 200; PostgreSQL accepts connections.
- Flyway V151 through V158 all successful in latest eight migration records.
- Effective trading mode PAPER; live-equity dispatch false. CI risk checks passed. No claim that every broker-specific runtime risk flag was separately exercised.
- Earlier read-only SSM command `8bc11e98-1c0a-4a47-a798-14874ea948f2` confirms the certification-job table exists and all 135 in-scope registry rows were NOT_CERTIFIED. No real-money test orders or strategy certification performed.
- P00-01 definition version 1 has no recorded acceptance receipt in the latest inspection.

## Existing work inventory and non-duplication

| Work | Evidence / disposition |
|---|---|
| Coverage ledger and pagination | [#2187](https://github.com/operationReact/AiTradingSystem/pull/2187), merged; platform/coverage acceptance separate |
| Eligibility registry | [#2195](https://github.com/operationReact/AiTradingSystem/pull/2195), merged; superseded state semantics corrected below |
| Certification orchestration | [#2196](https://github.com/operationReact/AiTradingSystem/pull/2196), merged |
| PAPER kill switch and square-off | [#2211](https://github.com/operationReact/AiTradingSystem/pull/2211), merged; live reconciliation incomplete |
| Signal status | [#2212](https://github.com/operationReact/AiTradingSystem/pull/2212), merged; full Mind runtime journey still incomplete |
| Upstox affordability | [#2215](https://github.com/operationReact/AiTradingSystem/pull/2215), merged; Flutter UI and unverified Angel One contracts incomplete |
| Walk-forward binding | [#2216](https://github.com/operationReact/AiTradingSystem/pull/2216), merged |
| Historical readiness tracker | [#2125](https://github.com/operationReact/AiTradingSystem/pull/2125), open documentation PR; its older AWS access blocker is superseded by successful SSM verification; historical evaluation readiness remains unestablished |
| Closing-session candle correction | [#2194](https://github.com/operationReact/AiTradingSystem/pull/2194), open |
| Dormant Upstox transport | [#2061](https://github.com/operationReact/AiTradingSystem/pull/2061), open |
| News rights | [#1875](https://github.com/operationReact/AiTradingSystem/pull/1875), open |
| Strategy manifest | [#2122](https://github.com/operationReact/AiTradingSystem/pull/2122), open |
| Room native retry tests | [#2220](https://github.com/operationReact/AiTradingSystem/pull/2220), open; separate scope |
| Delivery dashboard release | [#2154](https://github.com/operationReact/AiTradingSystem/pull/2154), open; do not infer that every listed PR needs merging |

This is the relevant Intraday inventory from the current repository and open-PR search, not a claim that every historical PR has been audited. Avoid duplicating the merged implementations or superseding concurrent work.

## Acceptance boundary

The baseline evidence is assembled for the operator. Prior [evidence packet](https://github.com/operationReact/AiTradingSystem/pull/2219#issuecomment-7294569201) contains the preceding timestamped observation. Production ticket acceptance remains separate from technical readiness, and the evidence ingress requires the existing private authenticated operator workflow documented in [runbook](../runbooks/trading-delivery-progress.md). An earlier attempted technical receipt submission was blocked; no receipt was created by that attempt. Do not fabricate REVIEW or VERIFIED, bypass access controls, approve the strategy catalogue/protocol, or enable LIVE dispatch. Remaining risks: no strategy evaluations established here, no device acceptance, account API edge deployment and broker/UI gaps remain unverified. These are downstream work, not claimed complete by this baseline.

Independent operator decision: pending.
