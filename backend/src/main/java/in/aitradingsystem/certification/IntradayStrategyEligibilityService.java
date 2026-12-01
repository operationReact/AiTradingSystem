package in.aitradingsystem.certification;

import com.fasterxml.jackson.databind.JsonNode;
import in.aitradingsystem.backtest.PaperBacktestService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * P02-06 eligibility registry service: seeds strategy definitions from the committed provisional
 * classification and answers executability for Mind and execution gates. Counts are derived from
 * rows; no denominator is hardcoded. Uncertified or ineligible strategies are never executable;
 * research-only reads are unrestricted.
 */
@Service
public class IntradayStrategyEligibilityService {
    private static final Logger LOG = LoggerFactory.getLogger(IntradayStrategyEligibilityService.class);
    private static final String RESOURCE = "intraday/intraday-strategy-classification.v1.json";
    private static final List<String> IN_SCOPE_CLASSIFICATIONS =
            List.of("ELIGIBLE_PROPOSED", "INTRADAY_HORIZON_BUT_DATA_BLOCKED");

    private final IntradayStrategyEligibilityRepository repository;
    private final ObjectMapper json;
    private final Clock clock;

    public IntradayStrategyEligibilityService(IntradayStrategyEligibilityRepository repository,
            ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Idempotently seed Intraday-scope strategy definitions from the committed classification.
     * Re-seeding updates only definition columns, preserving any evaluation already recorded.
     * @return number of in-scope strategy definitions upserted.
     */
    @Transactional
    public int seedFromClassification() {
        JsonNode root = readClassification();
        JsonNode entries = root.path("entries");
        if (!entries.isArray()) {
            throw new IllegalStateException("Classification resource has no entries array");
        }
        int seeded = 0;
        for (JsonNode e : entries) {
            String classification = e.path("intradayEligibilityProposal").asText("");
            boolean inScope = IN_SCOPE_CLASSIFICATIONS.contains(classification);
            if (!inScope) continue; // Only Intraday-scope strategies belong in this registry.
            List<String> horizons = new ArrayList<>();
            JsonNode h = e.path("supportedTradingHorizons");
            if (h.isArray()) h.forEach(n -> horizons.add(n.asText()));
            String dataReadiness = switch (classification) {
                case "ELIGIBLE_PROPOSED" -> "READY";
                case "INTRADAY_HORIZON_BUT_DATA_BLOCKED" -> "BLOCKED";
                default -> "UNKNOWN";
            };
            List<String> req = new ArrayList<>();
            e.path("requiredMarketData").forEach(n -> req.add(n.asText()));
            repository.upsertDefinition(
                e.path("strategyId").asText(), e.path("name").asText(), e.path("family").asText(),
                e.path("assetClass").asText("EQUITY"), horizons, true, classification,
                e.path("implementationStatus").asText("NOT_STARTED"),
                String.join("; ", req), dataReadiness);
            seeded++;
        }
        LOG.info("Seeded {} Intraday-scope strategy eligibility definitions", seeded);
        return seeded;
    }

    private JsonNode readClassification() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            return json.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + RESOURCE, e);
        }
    }

    public Optional<IntradayStrategyEligibility> find(String strategyId) {
        return strategyId == null ? Optional.empty() : repository.find(strategyId);
    }

    /** Fail-closed: a strategy with no registry row is never executable. */
    public boolean executableForPaper(String strategyId) {
        Instant now = clock.instant();
        return find(strategyId).map(row -> row.executableForPaper(now)).orElse(false);
    }

    public boolean executableForLive(String strategyId) {
        Instant now = clock.instant();
        return find(strategyId).map(row -> row.executableForLive(now)).orElse(false);
    }

    public List<IntradayStrategyEligibility> intradayScope() {
        return repository.findIntradayScope();
    }

    /**
     * Record a CERTIFICATION decision. This is an operator/owner action reached only through an
     * authenticated workflow; the orchestrator and the agent never call it to self-certify. Only
     * {@code CERTIFIED} / {@code REJECTED} and (for CERTIFIED) readiness flags are set here.
     */
    @org.springframework.transaction.annotation.Transactional
    public void recordCertificationDecision(String strategyId, String certificationStatus,
            String policyVersion, boolean paperReady, boolean liveReady, String certifiedBy,
            java.time.Instant expiresAt, String rationale) {
        var row = repository.find(strategyId);
        var policy = repository.findPolicy(policyVersion).orElse(null);
        var in = new CertificationDecisionGate.Input(certificationStatus, policyVersion, paperReady,
            liveReady, rationale, expiresAt, clock.instant(), row.isPresent(),
            row.map(IntradayStrategyEligibility::evaluationStatus).orElse(null),
            row.map(IntradayStrategyEligibility::dataReadiness).orElse(null),
            row.map(IntradayStrategyEligibility::certificationPolicyVersion).orElse(null),
            row.map(IntradayStrategyEligibility::backtestResult).orElse(null),
            row.map(IntradayStrategyEligibility::oosResult).orElse(null),
            row.map(IntradayStrategyEligibility::evidenceRefs).orElse(List.of()),
            policy);
        var reasons = new java.util.ArrayList<>(CertificationDecisionGate.blockingReasons(in));
        if ("CERTIFIED".equals(certificationStatus)
                && !repository.hasMatchingPersistedCertificationEvidence(strategyId, policyVersion,
                    row.map(IntradayStrategyEligibility::evidenceRefs).orElse(List.of()),
                    PaperBacktestService.CERTIFICATION_MIN_SESSIONS)) {
            reasons.add("PERSISTED_EVIDENCE_MISMATCH");
        }
        if (!reasons.isEmpty()) {
            // Fail closed: the decision is refused and nothing is written (no state, readiness or audit).
            throw new CertificationDecisionRefusedException(strategyId, reasons);
        }
        String from = row.orElseThrow().certificationStatus();
        boolean paperGranted = "CERTIFIED".equals(certificationStatus) && paperReady;
        // Live is never granted by a certification decision (enforced by the gate; re-asserted here).
        repository.applyDecision(strategyId, certificationStatus, policyVersion, paperGranted,
            certifiedBy, expiresAt, rationale);
        repository.appendAudit(strategyId, from, certificationStatus, policyVersion, certifiedBy,
            rationale, expiresAt, toJsonSnapshot(row.get().evidenceRefs()), paperGranted);
    }

    private static String toJsonSnapshot(List<String> refs) {
        var sb = new StringBuilder("[");
        for (int i = 0; i < refs.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(refs.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return sb.append(']').toString();
    }

    /** Thrown when a certification decision fails the mandatory-evidence gate. Nothing is written. */
    public static final class CertificationDecisionRefusedException extends RuntimeException {
        private final List<String> reasons;
        public CertificationDecisionRefusedException(String strategyId, List<String> reasons) {
            super("Certification decision refused for " + strategyId + ": " + String.join(",", reasons));
            this.reasons = List.copyOf(reasons);
        }
        public List<String> reasons() { return reasons; }
    }

    /** Strategy-level metrics derived from rows for the Implementation Control Center (batch E). */
    public EligibilitySummary summary() {
        return snapshot().summary();
    }

    /** A single row set and clock instant for both counters and individual eligibility views. */
    public EligibilitySnapshot snapshot() {
        var rows = List.copyOf(repository.findIntradayScope());
        Instant now = clock.instant();
        return new EligibilitySnapshot(now, rows, summarize(rows, now));
    }

    public record EligibilitySnapshot(Instant asOf, List<IntradayStrategyEligibility> rows,
                                      EligibilitySummary summary) {}

    static EligibilitySummary summarize(List<IntradayStrategyEligibility> rows, Instant now) {
        long implemented = rows.stream().filter(r -> !"NOT_STARTED".equals(r.implementationStatus())).count();
        long dataFeasible = rows.stream().filter(r -> "READY".equals(r.dataReadiness())).count();
        long dataBlocked = rows.stream().filter(r -> "BLOCKED".equals(r.dataReadiness())).count();
        long evaluated = rows.stream().filter(r -> "COMPLETED".equals(r.evaluationStatus())).count();
        long backtested = rows.stream().filter(r -> r.backtestResult() != null).count();
        long certified = rows.stream().filter(r -> "CERTIFIED".equals(r.effectiveCertificationStatus(now))).count();
        long paperReady = rows.stream().filter(r -> r.executableForPaper(now)).count();
        long liveReady = rows.stream().filter(r -> r.executableForLive(now)).count();
        return new EligibilitySummary(rows.size(), (int) implemented, (int) dataFeasible,
            (int) dataBlocked, (int) evaluated, (int) backtested, (int) certified, (int) paperReady,
            (int) liveReady);
    }

    public record EligibilitySummary(int totalIntradayScope, int implemented, int dataFeasible,
                                     int dataBlocked, int evaluated, int backtested, int certified,
                                     int paperReady, int liveReady) {}
}
