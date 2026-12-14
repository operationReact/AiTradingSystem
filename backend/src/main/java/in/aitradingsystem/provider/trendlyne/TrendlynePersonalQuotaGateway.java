package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.ParameterType;

/**
 * Internal personal research gateway. No execution controller, scheduler, startup call,
 * shared customer use or trading hook. The explicit local allocation must be
 * reconciled with usage outside MintTick before activation.
 */
@Service
public final class TrendlynePersonalQuotaGateway {
    public enum State { DISABLED, NO_ALLOCATION, INVALID_REQUEST, SECRET_UNAVAILABLE,
        LEDGER_UNAVAILABLE, QUOTA_EXHAUSTED, PROVIDER_FAILED, RECEIVED }
    public record Outcome(State state, JsonNode data) {}
    @FunctionalInterface
    interface Provider {
        JsonNode call(String endpoint, TrendlyneToolRequest request, TrendlyneRequestPlanner.Budget budget);
    }

    private final boolean enabled;
    private final TrendlyneQuotaLedger.Allocation allocation;
    private final TrendlyneQuotaLedger ledger;
    private final Supplier<String> endpoint;
    private final Provider provider;

    @Autowired
    public TrendlynePersonalQuotaGateway(TrendlyneQuotaLedger ledger,
            @Value("${MINTTICK_TRENDLYNE_PERSONAL_ENABLED:false}") boolean enabled,
            @Value("${MINTTICK_TRENDLYNE_PLAN:PRO}") TrendlyneRequestPlanner.Plan plan,
            @Value("${MINTTICK_TRENDLYNE_LOCAL_DAILY_ALLOCATION:0}") int daily,
            @Value("${MINTTICK_TRENDLYNE_LOCAL_MONTHLY_ALLOCATION:0}") int monthly) {
        this(ledger, enabled, new TrendlyneQuotaLedger.Allocation(plan,daily,monthly),
            TrendlynePersonalQuotaGateway::readEndpoint, new TrendlyneMcpDiscovery()::call);
    }

    TrendlynePersonalQuotaGateway(TrendlyneQuotaLedger ledger, boolean enabled,
            TrendlyneQuotaLedger.Allocation allocation, Supplier<String> endpoint, Provider provider) {
        this.ledger = Objects.requireNonNull(ledger);
        this.enabled = enabled;
        this.allocation = Objects.requireNonNull(allocation);
        this.endpoint = Objects.requireNonNull(endpoint);
        this.provider = Objects.requireNonNull(provider);
    }

    public record Status(boolean enabled, String plan, int dailyAllocation, int monthlyAllocation,
            Integer reserved24h, Integer reserved31d, Integer remainingLocalCalls,
            String state, boolean providerConnectivityVerified, String usageScope) {}

    /** Read-only visibility: no secret reads, provider requests or quota reservations. */
    public Status status() {
        TrendlyneQuotaLedger.Usage usage;
        try {
            usage = ledger.usage();
            if (usage == null) throw new IllegalStateException("Quota unavailable");
        } catch (RuntimeException ex) {
            return new Status(enabled, allocation.plan().name(), allocation.daily(), allocation.monthly(),
                null,null,null,"LEDGER_UNAVAILABLE",false,"MINTTICK_LOCAL_ROLLING");
        }
        int remaining = Math.max(0, Math.min(allocation.daily()-usage.used24h(),
                allocation.monthly()-usage.used31d()));
        String state = !enabled ? "DISABLED" : allocation.daily()==0 || allocation.monthly()==0
                ? "NO_ALLOCATION" : remaining==0 ? "QUOTA_EXHAUSTED" : "CONNECTIVITY_UNVERIFIED";
        return new Status(enabled, allocation.plan().name(), allocation.daily(), allocation.monthly(),
                usage.used24h(),usage.used31d(),remaining,state,false,"MINTTICK_LOCAL_ROLLING");
    }

    Outcome execute(TrendlyneToolRequest request) {
        if (!enabled) return failure(State.DISABLED);
        if (allocation.daily() == 0 || allocation.monthly() == 0) return failure(State.NO_ALLOCATION);
        if (request == null) return failure(State.INVALID_REQUEST);
        String url;
        try {
            url = endpoint.get();
            TrendlyneMcpDiscovery.endpoint(url);
        } catch (RuntimeException e) { return failure(State.SECRET_UNAVAILABLE); }
        TrendlyneQuotaLedger.Reservation reservation;
        try {
            reservation = ledger.reserve(allocation);
            if (reservation == null) return failure(State.LEDGER_UNAVAILABLE);
        } catch (RuntimeException e) { return failure(State.LEDGER_UNAVAILABLE); }
        if (!reservation.accepted()) return failure(State.QUOTA_EXHAUSTED);
        // The committed reservation authorizes exactly one attempted tool call.
        // Failed or ambiguous upstream attempts are never refunded or retried.
        try {
            JsonNode data = provider.call(url, request, new TrendlyneRequestPlanner.Budget(1,1,0));
            if (data == null || data.isNull()) return failure(State.PROVIDER_FAILED);
            return new Outcome(State.RECEIVED, data);
        } catch (RuntimeException e) { return failure(State.PROVIDER_FAILED); }
    }

    private static Outcome failure(State state) { return new Outcome(state,null); }

    private static String readEndpoint() {
        try (SsmClient client = SsmClient.builder().region(Region.AP_SOUTH_1)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(12))).build()) {
            var p = client.getParameter(GetParameterRequest.builder()
                .name(TrendlynePersonalResearchService.PARAMETER).withDecryption(true).build()).parameter();
            if (p == null || !TrendlynePersonalResearchService.PARAMETER.equals(p.name())
                || p.type() != ParameterType.SECURE_STRING || p.value() == null)
                throw new IllegalStateException("Secure configuration unavailable");
            return p.value();
        }
    }
}
