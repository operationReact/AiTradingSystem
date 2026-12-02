package in.aitradingsystem.provider.upstox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Slowly backfills every unambiguous active NSE cash equity into the owner
 * private Upstox archive. PostgreSQL enforces one request per two seconds per
 * owner, including across workers. No shared candle table is touched.
 */
@Component
@ConditionalOnProperty(name = {"MINTTICK_UPSTOX_OWNER_PRIVATE_HISTORY_ENABLED",
        "MINTTICK_UPSTOX_ANALYTICS_ENABLED"}, havingValue = "true")
public final class OwnerPrivateDailyHistoryCollector {
    private static final Logger log = LoggerFactory.getLogger(OwnerPrivateDailyHistoryCollector.class);
    private static final LocalDate HISTORY_FLOOR = LocalDate.of(2000, 1, 1);
    private static final Duration CATALOGUE_CACHE = Duration.ofMinutes(30);

    private final JdbcTemplate jdbc;
    private final OwnerPrivateDailyHistoryService history;
    private final Clock clock;
    private final String ownerSubject;
    private List<Long> instruments = List.of();
    private Instant catalogueReadAt = Instant.EPOCH;
    private int nextInstrument;
    private long attempts;

    public OwnerPrivateDailyHistoryCollector(JdbcTemplate jdbc,
            OwnerPrivateDailyHistoryService history, Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject) {
        this.jdbc = jdbc;
        this.history = history;
        this.clock = clock;
        this.ownerSubject = ownerSubject == null ? "" : ownerSubject.trim();
    }

    @Scheduled(fixedDelayString = "${minttick.upstox-owner-history.poll-ms:2000}")
    public synchronized void collectOne() {
        if (ownerSubject.isBlank()) return;
        if (instruments.isEmpty() || catalogueReadAt.plus(CATALOGUE_CACHE).isBefore(clock.instant())) {
            refreshCatalogue();
        }
        if (instruments.isEmpty()) return;
        long instrumentId = instruments.get(Math.floorMod(nextInstrument++, instruments.size()));
        attempts++;
        try {
            var result = history.acquireNext(ownerSubject, instrumentId, HISTORY_FLOOR);
            result.ifPresent(row -> {
                if (!row.complete() || attempts % 100 == 0) {
                    log.info("Upstox owner-private daily backfill symbol={} from={} through={} expected={} received={} status={}",
                            row.tradingSymbol(), row.fromDate(), row.throughDate(),
                            row.expectedSessions(), row.receivedSessions(), row.status());
                }
            });
        } catch (OwnerPrivateDailyHistoryService.DailyHistoryException failure) {
            if (attempts % 100 == 0 || "UPSTOX_RATE_LIMITED".equals(failure.code())) {
                log.warn("Upstox owner-private daily acquisition skipped code={} instrumentId={}",
                        failure.code(), instrumentId);
            }
        } catch (RuntimeException failure) {
            log.warn("Upstox owner-private daily acquisition failed safely instrumentId={}", instrumentId);
        }
    }

    private void refreshCatalogue() {
        instruments = jdbc.query("""
            SELECT min(i.instrument_id) AS instrument_id
              FROM instrument_master i
              JOIN instrument_catalogue_state s
                ON s.singleton_id=1 AND s.active_version=i.catalogue_version
             WHERE i.active AND i.exchange='NSE' AND i.exchange_segment='NSE_CM'
               AND i.trading_symbol LIKE '%-EQ'
               AND upper(i.trading_symbol) NOT LIKE '%NSETEST%'
               AND upper(i.trading_symbol) NOT LIKE 'DUMMY%'
               AND (coalesce(i.instrument_type,'')='' OR upper(i.instrument_type)='EQ')
             GROUP BY i.trading_symbol
            HAVING count(*)=1
             ORDER BY min(i.trading_symbol)
            """, (rs, row) -> rs.getLong("instrument_id"));
        catalogueReadAt = clock.instant();
        nextInstrument = 0;
        log.info("Upstox owner-private daily research catalogue refreshed: {} unambiguous NSE EQ listings",
                instruments.size());
    }
}
