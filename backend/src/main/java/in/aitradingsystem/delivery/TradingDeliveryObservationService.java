package in.aitradingsystem.delivery;

import in.aitradingsystem.api.FnoHistoryProgressController;
import in.aitradingsystem.backtest.PaperBacktestService;
import in.aitradingsystem.marketdata.FnoVerifiedCompletedOhlcvOiStore;
import in.aitradingsystem.certification.IntradayStrategyEligibility;
import in.aitradingsystem.certification.IntradayStrategyEligibilityRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Project committed source ledgers into durable, sanitized per-ticket metrics.
 * Never certifies a strategy, changes a ticket's accepted status, or places orders. */
@Service
public class TradingDeliveryObservationService {
    private final JdbcClient jdbc;
    private final Clock clock;
    private final FnoHistoryProgressController fno;
    private final FnoVerifiedCompletedOhlcvOiStore fnoSource;
    private final IntradayStrategyEligibilityRepository certificationEvidence;
    private final FnoOriginalSourceObservationService fnoOriginalSources;
    private final TradingDeliveryNotionProjectionAudit notionAudit;
    private final boolean notionConfigured;
    public TradingDeliveryObservationService(JdbcClient jdbc,Clock clock,FnoHistoryProgressController fno,
        IntradayStrategyEligibilityRepository certificationEvidence,
        FnoVerifiedCompletedOhlcvOiStore fnoSource,
        FnoOriginalSourceObservationService fnoOriginalSources,
        TradingDeliveryNotionProjectionAudit notionAudit,
        @Value("${MINTTICK_DELIVERY_NOTION_SYNC_ENABLED:false}") boolean notionEnabled,
        @Value("${MINTTICK_DELIVERY_NOTION_TOKEN:}") String notionToken) {
        this.jdbc=jdbc;this.clock=clock;this.fno=fno;this.certificationEvidence=certificationEvidence;this.fnoSource=fnoSource;
        this.fnoOriginalSources=fnoOriginalSources;
        this.notionAudit=notionAudit;
        this.notionConfigured=notionEnabled && notionToken!=null && !notionToken.isBlank();
    }
    private record Metric(String ticket,String metric,String source,String state,Long count,Instant at) {}

    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public boolean capture(String subject) {
        if(subject==null||subject.isBlank()) return false;
        var owners=jdbc.sql("""
            SELECT DISTINCT u.id FROM app_auth_identity i JOIN app_user u ON u.id=i.user_id
            WHERE i.provider='cognito' AND i.subject=:subject AND u.status='ACTIVE' AND u.role='CUSTOMER'
            """).param("subject",subject).query(UUID.class).list();
        if(owners.size()!=1) return false;
        UUID owner=owners.getFirst();
        Instant now=clock.instant();
        List<Metric> metrics=new ArrayList<>();
        for(String state:List.of("RUNNING","SUCCEEDED","INCOMPLETE","FAILED")) {
            add(metrics,"P01-05","HISTORY_WINDOWS_"+state,"OWNER_PRIVATE_HISTORY_CHECKPOINT",now,
                jdbc.sql("SELECT count(*) FROM owner_private_intraday_history_window WHERE owner_subject=:subject AND status=:state")
                    .param("subject",subject).param("state",state).query(Long.class).single());
        }
        for(String interval:List.of("FIVE_MINUTE","ONE_HOUR")) {
            add(metrics,"P01-03","STORED_"+interval+"_ROWS","OWNER_PRIVATE_CANDLE_LEDGER",now,
                jdbc.sql("SELECT count(*) FROM owner_private_intraday_candle WHERE owner_subject=:subject AND interval=:interval")
                    .param("subject",subject).param("interval",interval).query(Long.class).single());
        }
        // Shared daily source is captured once; long-term consumes the same data through SW-01.
        for(String status:List.of("RUNNING","SUCCEEDED","PARTIAL","FAILED")) {
            add(metrics,"SW-01","NSE_DAILY_BACKFILL_ATTEMPTS_"+status,"SHARED_BACKFILL_LEDGER",now,
                jdbc.sql("SELECT count(*) FROM candle_backfill_run WHERE exchange='NSE' AND interval='ONE_DAY' AND status=:status")
                    .param("status",status).query(Long.class).single());
        }
        add(metrics,"SW-01","NSE_DAILY_SYMBOLS_WITH_SUCCESSFUL_ATTEMPTS","SHARED_BACKFILL_LEDGER",now,
            jdbc.sql("SELECT count(DISTINCT trading_symbol) FROM candle_backfill_run WHERE exchange='NSE' AND interval='ONE_DAY' AND status='SUCCEEDED'")
                .query(Long.class).single());
        // The unscoped replay table does not prove owner-private result ownership. Only shared
        // market-candle runs are counted; intervals do not establish a holding-horizon certification.
        add(metrics,"P02-05","SHARED_INTRADAY_INTERVAL_REPLAY_ROWS","SHARED_BACKTEST_LEDGER",now,
            jdbc.sql("SELECT count(*) FROM paper_backtest_run WHERE data_source='MARKET_CANDLE' AND interval<>'ONE_DAY'")
                .query(Long.class).single());
        add(metrics,"SW-02","SHARED_DAILY_INTERVAL_REPLAY_ROWS","SHARED_BACKTEST_LEDGER",now,
            jdbc.sql("SELECT count(*) FROM paper_backtest_run WHERE data_source='MARKET_CANDLE' AND interval='ONE_DAY'")
                .query(Long.class).single());
        // F&O V102 is only one custody family, not proof for all 43 strategies or source rights.
        add(metrics,"FO-02","STORED_OHLCV_OI_SESSION_ROWS","FNO_V102_SOURCE_CUSTODY",now,
            jdbc.sql("SELECT count(*) FROM fno_verified_completed_ohlcv_oi_session WHERE retain_until>=CURRENT_DATE")
                .query(Long.class).single());
        // Use the actual original-source reader's rights, calendar, retention and
        // as-of constraints, rather than treating retained rows as usable evidence.
        // This narrow STR-176 candidate window is not a full F&O certification count.
        var fnoEligibility=fnoSource.inspectHistoricalEligibility(now);
        add(metrics,"FO-02","STR176_RIGHTS_JOINED_AS_OF_ROWS","FNO_V102_VERIFIED_SOURCE",now,
            fnoEligibility.rightsJoinedAsOfRows());
        add(metrics,"FO-02","STR176_POSSIBLE_SEVEN_SESSION_WINDOWS","FNO_V102_VERIFIED_SOURCE",now,
            fnoEligibility.possibleSevenSessionWindows());
        // Distinct original envelopes for STR-203..212, using the actual persisted
        // source readers' rights, canonical digest, expiry and uniqueness checks.
        // This is source custody, NOT historical/OOS certification or trading authority.
        var original=fnoOriginalSources.inspect(now);
        add(metrics,"FO-02","ORIGINAL_ENVELOPE_STRATEGIES_AUDITED","FNO_ORIGINAL_SOURCE_READERS_V1",now,original.audited());
        add(metrics,"FO-02","ORIGINAL_ENVELOPE_STRATEGIES_ATTESTED","FNO_ORIGINAL_SOURCE_READERS_V1",now,original.attested());
        add(metrics,"FO-02","ORIGINAL_ENVELOPE_STRATEGIES_MISSING","FNO_ORIGINAL_SOURCE_READERS_V1",now,original.missing());
        add(metrics,"FO-02","ORIGINAL_ENVELOPE_STRATEGIES_QUERY_FAILED","FNO_ORIGINAL_SOURCE_READERS_V1",now,original.unavailable());
        var preparation=fno.progress();
        if("PREPARATION_ONLY".equals(preparation.state()) && preparation.totalBatches()!=null) {
            Instant observed=Instant.parse(preparation.generatedAt());
            metrics.add(new Metric("FO-02","PREPARATION_BATCHES_TOTAL","FNO_PREPARATION_CHECKPOINT",
                "PREPARATION_ONLY",preparation.totalBatches().longValue(),observed));
            metrics.add(new Metric("FO-02","PREPARATION_BATCHES_DONE_OR_EMPTY","FNO_PREPARATION_CHECKPOINT",
                "PREPARATION_ONLY",preparation.completedBatches().longValue(),observed));
        } else {
            metrics.add(new Metric("FO-02","PREPARATION_BATCHES_TOTAL","FNO_PREPARATION_CHECKPOINT",
                "STALE".equals(preparation.state())?"STALE":"UNAVAILABLE",null,now));
        }
        for(String[] row:List.of(new String[]{"INTRADAY","P06-05","P07-01"},
                new String[]{"SWING","SW-07","SW-08"},new String[]{"LONG_TERM","LT-05","LT-06"})) {
            add(metrics,row[1],"MIND_PAPER_CYCLES","OWNER_MIND_PAPER_LEDGER",now,
                jdbc.sql("""
                    SELECT count(*) FROM mind_paper_cycle c JOIN customer_trading_room r
                    ON r.id=c.room_id AND r.user_id=c.user_id
                    WHERE c.user_id=:owner AND r.market_scope='EQUITY' AND r.focus=:focus
                    """).param("owner",owner).param("focus",row[0]).query(Long.class).single());
            add(metrics,row[2],"MIND_PAPER_FILLED_CYCLES","OWNER_MIND_PAPER_LEDGER",now,
                jdbc.sql("""
                    SELECT count(*) FROM mind_paper_cycle c JOIN customer_trading_room r
                    ON r.id=c.room_id AND r.user_id=c.user_id
                    WHERE c.user_id=:owner AND r.market_scope='EQUITY' AND r.focus=:focus AND c.outcome='FILLED'
                    """).param("owner",owner).param("focus",row[0]).query(Long.class).single());
        }
        add(metrics,"FO-08","FNO_PAPER_CYCLE_EVENTS","OWNER_FNO_PAPER_LEDGER",now,
            jdbc.sql("SELECT count(*) FROM mind_fno_paper_cycle_event WHERE user_id=:owner")
                .param("owner",owner).query(Long.class).single());
        add(metrics,"FO-08","FNO_PAPER_EVENTS_WITH_FILL","OWNER_FNO_PAPER_LEDGER",now,
            jdbc.sql("SELECT count(*) FROM mind_fno_paper_cycle_event WHERE user_id=:owner AND fill_id IS NOT NULL")
                .param("owner",owner).query(Long.class).single());
        add(metrics,"P08-04","LIVE_INTRADAY_UNRECONCILED_ORDERS","OWNER_LIVE_EQUITY_CUSTODY",now,
            jdbc.sql("SELECT count(*) FROM customer_live_equity_order WHERE user_id=:owner AND state IN ('SUBMITTING','UNKNOWN','ACKNOWLEDGED','PARTIALLY_FILLED')")
                .param("owner",owner).query(Long.class).single());
        // Inventory every persisted schema combination, not just the five current UI choices.
        // One owner-scoped grouped read covers legacy rooms without changing any room ID.
        var roomCounts=jdbc.sql("""
            SELECT market_scope,focus,mode,count(*) FROM customer_trading_room
            WHERE user_id=:owner GROUP BY market_scope,focus,mode
            """).param("owner",owner).query((rs,n)->java.util.Map.entry(
                rs.getString(1)+"_"+rs.getString(2)+"_"+rs.getString(3),rs.getLong(4))).list();
        var indexed=new java.util.HashMap<String,Long>();
        roomCounts.forEach(e->indexed.put(e.getKey(),e.getValue()));
        long explicit=0,legacy=0,unsupported=0;
        for(String scope:List.of("EQUITY","FNO","ALL")) {
            for(String focus:List.of("INTRADAY","SWING","LONG_TERM","HELP_ME_CHOOSE")) {
                for(String mode:List.of("PAPER","LIVE")) {
                    String key=scope+"_"+focus+"_"+mode;
                    long count=indexed.getOrDefault(key,0L);
                    add(metrics,"RM-01","ROOMS_"+key,"OWNER_ROOM_REGISTRY",now,count);
                    if("ALL".equals(scope)||"HELP_ME_CHOOSE".equals(focus)) legacy+=count;
                    else if("FNO".equals(scope)&&"LONG_TERM".equals(focus)) unsupported+=count;
                    else explicit+=count;
                }
            }
        }
        long total=roomCounts.stream().mapToLong(java.util.Map.Entry::getValue).sum();
        if(total!=explicit+legacy+unsupported) throw new IllegalStateException("Unrecognized room registry combination");
        add(metrics,"RM-01","TOTAL_OWNER_ROOMS","OWNER_ROOM_REGISTRY",now,total);
        add(metrics,"RM-01","EXPLICIT_PRODUCT_ROOMS","OWNER_ROOM_REGISTRY",now,explicit);
        add(metrics,"RM-02","LEGACY_OR_UNSUPPORTED_ROOM_COMBINATIONS","OWNER_ROOM_REGISTRY",now,legacy+unsupported);
        add(metrics,"RM-02","LEGACY_OR_AMBIGUOUS_ROOMS","OWNER_ROOM_REGISTRY",now,legacy);
        add(metrics,"RM-02","UNSUPPORTED_FNO_LONG_TERM_ROOMS","OWNER_ROOM_REGISTRY",now,unsupported);
        // Shared delivery operations are observable separately from reviewed ticket acceptance.
        add(metrics,"SH-01","REGISTERED_TICKET_DEFINITIONS","DELIVERY_REGISTRY",now,
            jdbc.sql("SELECT count(*) FROM trading_delivery_ticket").query(Long.class).single());
        add(metrics,"SH-01","REGISTERED_DEPENDENCY_EDGES","DELIVERY_REGISTRY",now,
            jdbc.sql("SELECT count(*) FROM trading_delivery_dependency").query(Long.class).single());
        add(metrics,"SH-02","PERSISTED_DELIVERY_RECEIPTS","DELIVERY_RECEIPT_LEDGER",now,
            jdbc.sql("SELECT count(*) FROM trading_delivery_event").query(Long.class).single());
        add(metrics,"SH-02","TICKETS_WITH_RECEIPTS","DELIVERY_RECEIPT_LEDGER",now,
            jdbc.sql("SELECT count(DISTINCT ticket_id) FROM trading_delivery_event").query(Long.class).single());
        add(metrics,"SH-04","SOURCE_RUN_RECEIPTS","DELIVERY_RECEIPT_LEDGER",now,
            jdbc.sql("""
                SELECT count(*) FROM trading_delivery_source_provenance
                """).query(Long.class).single());
        for(String kind:List.of("GITHUB_MERGED_PR","GITHUB_CI","GITHUB_DEPLOYMENT_WORKFLOW"))
            add(metrics,"SH-06",kind+"_SOURCES","DELIVERY_EXTERNAL_SOURCE_LEDGER",now,
                jdbc.sql("SELECT count(*) FROM trading_delivery_external_source WHERE source_kind=:kind")
                    .param("kind",kind).query(Long.class).single());
        // A cached provider result must retain its original check timestamp.
        // Dashboard polling cannot turn an old provider result into new evidence.
        var github=jdbc.sql("SELECT status,last_checked_at FROM trading_delivery_github_control WHERE id=1")
            .query((rs,n)->{
                String status=rs.getString(1);
                var checked=rs.getTimestamp(2);
                boolean available="AVAILABLE".equals(status) && checked!=null;
                String state=available?"OBSERVED":("NOT_CONNECTED".equals(status)?"NOT_CONNECTED":"UNAVAILABLE");
                return new Metric("SH-04","GITHUB_SOURCE_CONNECTION","GITHUB_PROVIDER",
                    state,available?1L:null,checked==null?now:checked.toInstant());
            }).single();
        metrics.add(github);
        for(String syncState:List.of("SYNCED","BLOCKED","RETRY")) {
            add(metrics,"SH-05","NOTION_MIRROR_"+syncState,"DELIVERY_NOTION_SYNC_LEDGER",now,
                jdbc.sql("SELECT count(*) FROM trading_delivery_notion_sync WHERE status=:state")
                    .param("state",syncState).query(Long.class).single());
        }
        metrics.add(new Metric("SH-05","NOTION_MIRROR_CONFIGURATION","DELIVERY_NOTION_SYNC_LEDGER",
            notionConfigured?"OBSERVED":"NOT_CONNECTED",notionConfigured?1L:null,now));
        // Aggregate counts alone cannot demonstrate row-level parity. Compare the
        // current canonical projection hash for every receipt with fresh v6 readbacks.
        if(notionConfigured) {
            var audit=notionAudit.inspect(now);
            add(metrics,"SH-05","NOTION_PROJECTIONS_EXPECTED","NOTION_READBACK_V6",now,audit.expected());
            add(metrics,"SH-05","NOTION_PROJECTIONS_READBACK_MATCHED","NOTION_READBACK_V6",now,audit.matched());
            add(metrics,"SH-05","NOTION_PROJECTIONS_READBACK_PENDING","NOTION_READBACK_V6",now,audit.expected()-audit.matched());
        } else {
            for(String metric:List.of("NOTION_PROJECTIONS_EXPECTED","NOTION_PROJECTIONS_READBACK_MATCHED","NOTION_PROJECTIONS_READBACK_PENDING"))
                metrics.add(new Metric("SH-05",metric,"NOTION_READBACK_V6","NOT_CONNECTED",null,now));
        }
        // V154 is a provisional registry, not independent certification evidence.
        // Project its persisted states separately and never infer certification from a seed,
        // a mutable PASS flag, a count of strategies or a readiness boolean.
        var eligibility=jdbc.sql("""
            SELECT certification_status,count(*) FROM intraday_strategy_eligibility
             WHERE intraday_in_scope=TRUE GROUP BY certification_status
            """).query((rs,n)->java.util.Map.entry(rs.getString(1),rs.getLong(2))).list();
        long registryRows=eligibility.stream().mapToLong(java.util.Map.Entry::getValue).sum();
        if(registryRows==0) {
            metrics.add(new Metric("P02-06","ELIGIBILITY_REGISTRY_ROWS","INTRADAY_ELIGIBILITY_REGISTRY",
                "UNAVAILABLE",null,now));
        } else {
            add(metrics,"P02-06","ELIGIBILITY_REGISTRY_ROWS","INTRADAY_ELIGIBILITY_REGISTRY",now,registryRows);
            var byStatus=new java.util.HashMap<String,Long>();
            eligibility.forEach(e->byStatus.put(e.getKey(),e.getValue()));
            for(String status:List.of("NOT_CERTIFIED","POLICY_PENDING","DATA_BLOCKED","EVIDENCE_INSUFFICIENT","CERTIFIED","REJECTED","EXPIRED","RECERTIFICATION_REQUIRED"))
                add(metrics,"P02-06","REGISTRY_REPORTED_"+status,"INTRADAY_ELIGIBILITY_REGISTRY",now,
                    byStatus.getOrDefault(status,0L));
        }
        // This adapter observes the persisted certification pipeline but never casts an
        // acceptance decision. A registry PASS is counted only when both run references,
        // job policy, strategy/dataset identity and every persisted walk-forward fold match.
        var certificationRows=certificationEvidence.findIntradayScope();
        // Keep reported decisions distinct from effective eligibility at the observation clock.
        if (!certificationRows.isEmpty()) {
            add(metrics,"P02-06","EFFECTIVE_CERTIFIED","INTRADAY_ELIGIBILITY_REGISTRY",now,
                certificationRows.stream().filter(row -> "CERTIFIED".equals(row.effectiveCertificationStatus(now))).count());
            add(metrics,"P11-01","EFFECTIVE_EXPIRED","INTRADAY_ELIGIBILITY_REGISTRY",now,
                certificationRows.stream().filter(row -> "EXPIRED".equals(row.effectiveCertificationStatus(now))).count());
            add(metrics,"P02-06","EFFECTIVE_PAPER_READY","INTRADAY_ELIGIBILITY_REGISTRY",now,
                certificationRows.stream().filter(row -> row.executableForPaper(now)).count());
            add(metrics,"P02-06","EFFECTIVE_LIVE_READY","INTRADAY_ELIGIBILITY_REGISTRY",now,
                certificationRows.stream().filter(row -> row.executableForLive(now)).count());
        } else {
            for(String metric:List.of("EFFECTIVE_CERTIFIED","EFFECTIVE_PAPER_READY","EFFECTIVE_LIVE_READY"))
                metrics.add(new Metric("P02-06",metric,"INTRADAY_ELIGIBILITY_REGISTRY","UNAVAILABLE",null,now));
            metrics.add(new Metric("P11-01","EFFECTIVE_EXPIRED","INTRADAY_ELIGIBILITY_REGISTRY","UNAVAILABLE",null,now));
        }
        long evidenceCandidates=certificationRows.stream().filter(row ->
            "COMPLETED".equals(row.evaluationStatus()) && "PASS".equals(row.backtestResult())
                && "PASS".equals(row.oosResult())).count();
        long validatedPairs=0;
        for(IntradayStrategyEligibility row:certificationRows) {
            if("COMPLETED".equals(row.evaluationStatus()) && "PASS".equals(row.backtestResult())
                    && "PASS".equals(row.oosResult())
                    && certificationEvidence.hasMatchingPersistedCertificationEvidence(
                        row.strategyId(),row.certificationPolicyVersion(),row.evidenceRefs(),
                        PaperBacktestService.CERTIFICATION_MIN_SESSIONS)) {
                validatedPairs++;
            }
        }
        long certificationJobs=jdbc.sql("SELECT count(*) FROM intraday_certification_job")
            .query(Long.class).single();
        long certificationItems=jdbc.sql("SELECT count(*) FROM intraday_certification_job_item")
            .query(Long.class).single();
        add(metrics,"P02-06","CERTIFICATION_JOBS_OBSERVED","INTRADAY_CERTIFICATION_JOB_LEDGER",now,certificationJobs);
        add(metrics,"P02-06","CERTIFICATION_ITEMS_OBSERVED","INTRADAY_CERTIFICATION_JOB_LEDGER",now,certificationItems);
        metrics.add(new Metric("P02-06","INDEPENDENT_CERTIFICATION_EVIDENCE_ADAPTER",
            "PERSISTED_CERTIFICATION_RUNS","OBSERVED",
            evidenceCandidates,now));
        add(metrics,"P02-06","PERSISTED_RUN_PAIRS_VALIDATED","PERSISTED_CERTIFICATION_RUNS",now,validatedPairs);
        add(metrics,"P02-06","PERSISTED_RUN_PAIRS_REJECTED","PERSISTED_CERTIFICATION_RUNS",now,
            evidenceCandidates-validatedPairs);
        // Swing/F&O/long-term certification sources have separate registries and remain disconnected.
        for(String ticket:List.of("SW-03","FO-05","LT-04"))
            metrics.add(new Metric(ticket,"INDEPENDENT_CERTIFICATION","CERTIFICATION_REGISTRY","NOT_CONNECTED",null,now));
        // Commit the whole observation set atomically; failed refresh leaves timestamped prior evidence.
        jdbc.sql("DELETE FROM trading_delivery_observation WHERE owner_subject=:subject")
            .param("subject",subject).update();
        for(Metric m:metrics) {
            jdbc.sql("""
                INSERT INTO trading_delivery_observation(owner_subject,owner_id,ticket_id,metric,source,state,metric_count,observed_at)
                VALUES(:subject,:owner,:ticket,:metric,:source,:state,:count,:at)
                """).param("subject",subject).param("owner",owner).param("ticket",m.ticket()).param("metric",m.metric())
                .param("source",m.source()).param("state",m.state())
                .param("count",m.count(),java.sql.Types.BIGINT)
                .param("at",java.sql.Timestamp.from(m.at())).update();
        }
        return true;
    }
    private static void add(List<Metric> metrics,String ticket,String metric,String source,Instant at,long count) {
        metrics.add(new Metric(ticket,metric,source,"OBSERVED",count,at));
    }
}
