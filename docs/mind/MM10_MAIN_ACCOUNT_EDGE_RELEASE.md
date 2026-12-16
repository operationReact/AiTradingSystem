# Main-only account proxy publication

The existing API Gateway and private Lambda serve api.minttick.com. Historically, code publication was authorized only from dev. This change makes main the sole code publication branch, retaining the existing dev local-CORS role without Lambda UpdateFunctionCode. The new main role may update only the existing proxy Lambda's code, read its configuration and inspect the existing stack. No wildcard repository/branch trust, order capability, network, DNS or CORS changes.

## Controlled rollout

1. Review this PR's exact-head edge and CloudFormation tests and merge to main only after successful validation. Do not trigger code publication before the new role exists.
2. Review a CloudFormation change set for the existing minttick-account-api stack against approved main. Expect only the new narrow IAM role, removal of the dev role's Lambda write permission and the corresponding output. Reject unexpected changes, especially Lambda code/configuration, networking, API routes, CORS, DNS or identity resources. The template includes inline Lambda code; compare the actual change set, do not assume it is IAM-only.
3. An authorized AWS operator applies the reviewed IAM transition. Confirm exact main subject, exact function ARN and dev write removal. No direct unreviewed IAM update or secret handling.
4. Submit a one-file publication request on main using the existing request file. The workflow validates its exact JSON and deploys account_proxy.py from the triggering approved main revision.
5. Verify AWS Lambda CodeSha256 and workflow receipt; verify TLS, JWT rejection, admin route denial, owner-only read endpoints and non-owner isolation. No real-money execution or capital approval.
6. If rollback is required, use a reviewed main revert and the same narrow publication path. Do not re-enable dev publication to bypass the policy.

This PR does not change actual AWS IAM, publish code, or establish owner-authenticated runtime evidence. Those require the reviewed transition and exact-release verification.
