package in.aitradingsystem.certification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Seeds the P02-06 eligibility registry definitions on startup (idempotent). A seeding failure is
 * logged and never blocks application start; evaluation data is unaffected.
 */
@Component
@ConditionalOnProperty(name = "minttick.intraday.eligibility.seed-on-startup",
        havingValue = "true", matchIfMissing = true)
public class IntradayStrategyEligibilitySeeder implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(IntradayStrategyEligibilitySeeder.class);
    private final IntradayStrategyEligibilityService service;

    public IntradayStrategyEligibilitySeeder(IntradayStrategyEligibilityService service) {
        this.service = service;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            service.seedFromClassification();
        } catch (RuntimeException e) {
            LOG.warn("Intraday eligibility seeding skipped: {}", e.getMessage());
        }
    }
}
