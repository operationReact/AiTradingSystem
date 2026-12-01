package in.aitradingsystem.certification;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure, fail-closed rules for a certification DECISION. Side-effect free so the rules are fully
 * unit-testable. Returns the list of blocking reasons; an empty list means the decision may be
 * recorded. A CERTIFIED decision requires every mandatory piece of evidence; the absence of any one of
 * them rejects the decision.
 *
 * <p>An operator decision never grants live trading. {@code liveRequested} is always rejected here:
 * live readiness is a separate, owner-approved decision (P08-06) and is not part of certification.
 */
public final class CertificationDecisionGate {
    private CertificationDecisionGate() {}

    public static final List<String> DECISIONS =
            List.of("CERTIFIED", "REJECTED", "EXPIRED", "RECERTIFICATION_REQUIRED");

    public record Input(
            String requestedStatus,
            String requestedPolicyVersion,
            boolean paperRequested,
            boolean liveRequested,
            String rationale,
            Instant expiresAt,
            Instant now,
            // Registry state of the strategy at decision time.
            boolean rowExists,
            String evaluationStatus,
            String dataReadiness,
            String rowPolicyVersion,
            String backtestResult,
            String oosResult,
            List<String> evidenceRefs,
            // Approved policy state (null policy = no such policy row).
            Policy policy) {}

    public record Policy(String status, boolean thresholdsRecorded, String approvedBy,
                         Integer maxValidityDays) {}

    private static boolean hasCanonicalRunReferences(List<String> refs) {
        if (refs == null || refs.size() != 2) return false;
        boolean backtest = false;
        boolean walkForward = false;
        for (String ref : refs) {
            if (ref == null) return false;
            String prefix;
            if (ref.startsWith("backtest:")) {
                if (backtest) return false;
                backtest = true;
                prefix = "backtest:";
            } else if (ref.startsWith("walkforward:")) {
                if (walkForward) return false;
                walkForward = true;
                prefix = "walkforward:";
            } else {
                return false;
            }
            String value = ref.substring(prefix.length());
            try {
                java.util.UUID parsed = java.util.UUID.fromString(value);
                if (!parsed.toString().equalsIgnoreCase(value)) return false;
            } catch (IllegalArgumentException ex) {
                return false;
            }
        }
        return backtest && walkForward;
    }

    public static List<String> blockingReasons(Input in) {
        var reasons = new ArrayList<String>();
        if (!DECISIONS.contains(in.requestedStatus())) {
            reasons.add("UNSUPPORTED_DECISION");
            return reasons;
        }
        if (!in.rowExists()) {
            reasons.add("STRATEGY_NOT_IN_REGISTRY");
            return reasons;
        }
        if (in.rationale() == null || in.rationale().isBlank() || in.rationale().length() > 600) {
            reasons.add("RATIONALE_REQUIRED");
        }
        if (in.liveRequested()) {
            reasons.add("LIVE_NOT_GRANTED_BY_CERTIFICATION");
        }
        if (!"CERTIFIED".equals(in.requestedStatus())) {
            // Non-certifying decisions only record a state change and never grant readiness.
            return reasons;
        }
        // Data-blocked strategies are never certified, whether or not paper readiness is requested.
        if (!"READY".equals(in.dataReadiness())) {
            reasons.add("DATA_NOT_READY");
        }
        if (!"COMPLETED".equals(in.evaluationStatus())) {
            reasons.add("EVALUATION_NOT_COMPLETED");
        }
        if (!"PASS".equals(in.backtestResult())) {
            reasons.add("BACKTEST_EVIDENCE_MISSING");
        }
        if (!"PASS".equals(in.oosResult())) {
            reasons.add("OUT_OF_SAMPLE_EVIDENCE_MISSING");
        }
        if (!hasCanonicalRunReferences(in.evidenceRefs())) {
            reasons.add("REPRODUCIBLE_EVIDENCE_REFERENCE_MISSING");
        }
        if (in.requestedPolicyVersion() == null || in.requestedPolicyVersion().isBlank()
                || !in.requestedPolicyVersion().equals(in.rowPolicyVersion())) {
            reasons.add("POLICY_VERSION_MISMATCH");
        }
        Policy p = in.policy();
        if (p == null) {
            reasons.add("POLICY_NOT_FOUND");
        } else {
            if (!"APPROVED".equals(p.status())) {
                reasons.add("POLICY_NOT_APPROVED");
            }
            if (!p.thresholdsRecorded()) {
                reasons.add("ACCEPTANCE_THRESHOLDS_NOT_APPROVED");
            }
            if (p.approvedBy() == null || p.approvedBy().isBlank()) {
                reasons.add("POLICY_APPROVER_MISSING");
            }
            if (p.maxValidityDays() == null) {
                reasons.add("POLICY_VALIDITY_UNDEFINED");
            }
        }
        if (in.expiresAt() == null || in.now() == null || !in.expiresAt().isAfter(in.now())) {
            reasons.add("CERTIFICATION_EXPIRY_REQUIRED");
        } else if (p != null && p.maxValidityDays() != null
                && in.expiresAt().isAfter(in.now().plus(Duration.ofDays(p.maxValidityDays())))) {
            reasons.add("EXPIRY_EXCEEDS_POLICY_MAXIMUM");
        }
        return reasons;
    }
}
