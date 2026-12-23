package in.aitradingsystem.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Option setups expire within 90 seconds, so the PAPER entry/exit worker must not queue behind slow
 * scans or board refreshes. Every other job keeps the shared, strictly serial scheduler.
 */
@Configuration(proxyBeanMethods = false)
public class SchedulingConfig {
    public static final String OPTION_PAPER = "optionPaperTaskScheduler";
    /** One-minute option price history: must neither delay the PAPER worker nor wait behind slow scans. */
    public static final String OPTION_RECORD = "optionRecordTaskScheduler";

    /** Default for all @Scheduled jobs that do not name a scheduler (resolved by this bean name). */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        return single("scheduling-");
    }

    @Bean(OPTION_PAPER)
    ThreadPoolTaskScheduler optionPaperTaskScheduler() {
        return single("option-paper-");
    }

    @Bean(OPTION_RECORD)
    ThreadPoolTaskScheduler optionRecordTaskScheduler() {
        return single("option-record-");
    }

    private static ThreadPoolTaskScheduler single(String prefix) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(prefix);
        return scheduler;
    }
}
