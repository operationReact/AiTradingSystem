package in.aitradingsystem.provider.trendlyne;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.ParameterType;

/**
 * Internal, opt-in personal research service. No startup request, scheduler,
 * controller, order execution, or persistence. Runtime IAM must grant only the
 * named parameter. Do not expose this service through shared customer routes.
 */
@Service
public final class TrendlynePersonalResearchService {
    static final String PARAMETER = "/minttick/personal/trendlyne/mcp-url";
    private final boolean enabled;
    public TrendlynePersonalResearchService(
            @Value("${MINTTICK_TRENDLYNE_PERSONAL_ENABLED:false}") boolean enabled) {
        this.enabled = enabled;
    }

    public enum State { DISABLED, SECRET_UNAVAILABLE, DISCOVERY_FAILED, DISCOVERED }
    public record Outcome(State state, TrendlyneMcpDiscovery.Catalog catalog) {}

    public Outcome discoverCatalog() {
        if (!enabled) return new Outcome(State.DISABLED, null);
        try (SsmClient client = SsmClient.builder().region(Region.AP_SOUTH_1)
            .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(12))).build()) {
            return discover(client);
        } catch (RuntimeException e) {
            return new Outcome(State.SECRET_UNAVAILABLE, null);
        }
    }

    Outcome discover(SsmClient client) {
        if (!enabled) return new Outcome(State.DISABLED, null);
        String url;
        try {
            var parameter = client.getParameter(GetParameterRequest.builder()
                .name(PARAMETER).withDecryption(true).build()).parameter();
            if (parameter == null || !PARAMETER.equals(parameter.name())
                || parameter.type() != ParameterType.SECURE_STRING || parameter.value() == null)
                return new Outcome(State.SECRET_UNAVAILABLE, null);
            url = parameter.value();
            TrendlyneMcpDiscovery.endpoint(url);
        } catch (RuntimeException e) {
            return new Outcome(State.SECRET_UNAVAILABLE, null);
        }
        try {
            return new Outcome(State.DISCOVERED, new TrendlyneMcpDiscovery().discover(url));
        } catch (RuntimeException e) {
            return new Outcome(State.DISCOVERY_FAILED, null);
        }
    }
}
