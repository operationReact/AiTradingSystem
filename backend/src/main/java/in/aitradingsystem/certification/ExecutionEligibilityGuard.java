package in.aitradingsystem.certification;

import java.time.Clock;
import org.springframework.stereotype.Service;

/**
 * Execution-boundary enforcement of the P02-06 registry. Every component that can place an order calls
 * {@link #check} with a context it decides itself (never one taken from a client), immediately before
 * the order is produced. A denial must stop the order; the caller audits the reason.
 *
 * <p>Fail-closed: an unknown strategy, a missing registry row, an expired or uncertified strategy, or
 * a context that is not permitted all deny. Research remains available without an order path.
 */
@Service
public class ExecutionEligibilityGuard {
    private final IntradayStrategyEligibilityService eligibility;
    private final Clock clock;

    public ExecutionEligibilityGuard(IntradayStrategyEligibilityService eligibility, Clock clock) {
        this.eligibility = eligibility;
        this.clock = clock;
    }

    public ExecutionEligibilityRules.Decision check(ExecutionContext context, String strategyCode) {
        String registryId = ExecutionEligibilityRules.registryIdFor(strategyCode);
        IntradayStrategyEligibility record = registryId == null ? null
                : eligibility.find(registryId).orElse(null);
        return ExecutionEligibilityRules.decide(context, strategyCode, record, clock.instant());
    }
}
