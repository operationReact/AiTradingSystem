package in.aitradingsystem.backtest;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.mind.MindResearchOpportunity;
import java.util.List;
import in.aitradingsystem.marketdata.MindHistoryIngestionService;
import in.aitradingsystem.scanner.MindRegimeShadowSelection;
import in.aitradingsystem.scanner.ScanContext;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Explicit owner-private, single-instrument shadow comparison against persisted
 * 200-session replay. Not scheduled, not a tick callback, not an order authority.
 * Historical evaluator revision is disclosed, never treated as current certification.
 */
@Service
public class MindPersistedRegimeShadowService {
    private final JdbcTemplate jdbc;
    private final MindHistoryIngestionService ingestion;
    private final InstrumentMasterService instruments;
    private final ObjectMapper mapper;
    private final MindRegimeShadowSelection shadow=new MindRegimeShadowSelection();
    public MindPersistedRegimeShadowService(JdbcTemplate jdbc,MindHistoryIngestionService ingestion,
            InstrumentMasterService instruments,ObjectMapper mapper){
        this.jdbc=jdbc;this.ingestion=ingestion;this.instruments=instruments;this.mapper=mapper;
    }
    record Stored(String revision,Instant availableAt,String json){}
    public record Comparison(String historicalRevision,Instant evidenceAvailableAt,
                             MindRegimeShadowSelection.Reading reading,List<MindResearchOpportunity> opportunities){
        public Comparison{opportunities=List.copyOf(opportunities);}
    }

    @Transactional(readOnly=true,timeout=10)
    public Optional<Comparison> compare(String subject,UUID run,ScanContext context){
        if(!ingestion.authorizes(subject))throw new SecurityException("Owner authorization required");
        if(run==null||context==null||context.candles().isEmpty()
                ||!"NSE".equals(context.exchange())||!"FIVE_MINUTE".equals(context.interval()))
            return Optional.empty();
        var instrument=instruments.requireActiveInstrument(context.instrumentId());
        if(instrument==null||!"NSE_CM".equals(instrument.exchangeSegment())
                ||!"NSE".equals(instrument.exchange())
                ||!context.tradingSymbol().equals(instrument.tradingSymbol())
                ||instrument.catalogueVersion()==null||instrument.symbolToken()==null
                ||context.candles().stream().anyMatch(c->!instrument.catalogueVersion().equals(c.catalogueVersion())
                    ||!instrument.symbolToken().equals(c.symbolToken())))
            return Optional.empty();
        var rows=jdbc.query("""
            SELECT e.evaluator_revision,e.updated_at,e.result_json::text
            FROM mind_history_extended_replay e
            JOIN mind_history_ingestion_replay q ON q.run_id=e.run_id AND q.instrument_id=e.instrument_id
            JOIN mind_history_ingestion_run r ON r.id=e.run_id
            WHERE r.owner_subject=? AND e.run_id=? AND e.instrument_id=?
              AND q.symbol=? AND q.catalogue_version=?
              AND e.cohort_key='PRE_CAS_200_V1' AND e.state='COMPLETE_UNCERTIFIED'
              AND e.date_from=DATE '2025-10-07' AND e.date_through=DATE '2026-07-31'
              AND e.development_sessions=100 AND e.holdout_sessions=100
              AND e.evaluation_count=100 AND e.strategy_count=75
              AND e.updated_at<=? AND octet_length(e.result_json::text)<=4194304
            """,(rs,n)->new Stored(rs.getString(1),rs.getTimestamp(2).toInstant(),rs.getString(3)),
                subject,run,context.instrumentId(),context.tradingSymbol(),instrument.catalogueVersion(),
                java.sql.Timestamp.from(context.evaluatedAt()));
        if(rows.size()!=1)return Optional.empty();
        var row=rows.getFirst();
        if(row.revision()==null||!row.revision().matches("[a-f0-9]{40}")
                ||row.availableAt()==null||row.availableAt().isAfter(context.evaluatedAt())
                ||row.json()==null)return Optional.empty();
        try{
            var batch=mapper.readValue(row.json(),IntradayResearchBatchBacktestService.Batch.class);
            if(batch==null||batch.sessions()!=200||batch.developmentSessions()!=100||batch.holdoutSessions()!=100
                    ||!LocalDate.of(2025,10,7).equals(batch.from())||!LocalDate.of(2026,7,31).equals(batch.to())
                    ||batch.evaluations().size()!=100||!context.tradingSymbol().equals(batch.symbol()))
                return Optional.empty();
            var reading=shadow.compare(context,batch,row.availableAt());
            return Optional.of(new Comparison(row.revision(),row.availableAt(),reading,
                    normalize(context,reading,row.revision(),row.availableAt())));
        }catch(com.fasterxml.jackson.core.JsonProcessingException malformed){
            return Optional.empty();
        }
    }
    public record BatchRanking(int requested, int unavailable, int noMatch,
            in.aitradingsystem.mind.MindResearchOpportunityRanker.Report ranking) {}

    /** Explicit owner-private bounded research request. Not a tick callback or a
     * scheduler. Reuse existing validated candle contexts and persisted replay;
     * no new provider calls, downloads, account reads or execution.
     */
    @Transactional(readOnly=true,timeout=10)
    public BatchRanking compareRanked(String subject, UUID run, Instant cutoff, List<ScanContext> contexts) {
        if (!ingestion.authorizes(subject)) throw new SecurityException("Owner authorization required");
        if (run == null || cutoff == null || contexts == null || contexts.size() > 50)
            throw new IllegalArgumentException("Bounded research batch required");
        var snapshot = List.copyOf(contexts);
        var ids = new java.util.HashSet<Long>();
        for (var c : snapshot) {
            if (!cutoff.equals(c.evaluatedAt()) || !ids.add(c.instrumentId()))
                throw new IllegalArgumentException("Unique instruments and identical evaluation cutoff required");
        }
        int unavailable = 0, noMatch = 0;
        var items = new java.util.ArrayList<MindResearchOpportunity>();
        for (var c : snapshot) {
            var comparison = compare(subject, run, c);
            if (comparison.isEmpty()) unavailable++;
            else if (comparison.get().opportunities().isEmpty()) noMatch++;
            else items.addAll(comparison.get().opportunities());
        }
        return new BatchRanking(snapshot.size(), unavailable, noMatch,
                in.aitradingsystem.mind.MindResearchOpportunityRanker.rank(cutoff, items));
    }

    /** Existing owner-private comparison is the only adapter for now. Conflicts,
     * missing evidence and unconfirmed candidates never enter the opportunity list.
     * Do not convert to RankedOpportunityV2 or fabricate calibrated probabilities. */
    static List<MindResearchOpportunity> normalize(ScanContext context,MindRegimeShadowSelection.Reading reading,
            String revision,Instant evidenceAvailableAt){
        if(reading.status()!=MindRegimeShadowSelection.Status.COMPLETE_UNCERTIFIED
                ||reading.posture()!=MindRegimeShadowSelection.Posture.RESEARCH_ONLY_MATCH)return List.of();
        var expiry=context.candles().getLast().candleTime().plusSeconds(600);
        return reading.candidates().stream()
                .filter(c->c.match()==MindRegimeShadowSelection.Match.SHADOW_MATCH_UNCERTIFIED)
                .map(c->new MindResearchOpportunity(MindResearchOpportunity.Product.EQUITY,
                        MindResearchOpportunity.Horizon.INTRADAY,
                        MindResearchOpportunity.Direction.valueOf(c.direction().name()),
                        context.instrumentId(),context.tradingSymbol(),c.strategyId(),context.evaluatedAt(),expiry,
                        reading.regime(),reading.methodology(),
                        "PRE_CAS_200_V1_20251007_20260731_FEE5_SLIPPAGE5_PER_SIDE",revision,evidenceAvailableAt,
                        c.developmentRank(),c.developmentTrades(),c.developmentMeanNetBps(),
                        c.holdoutTrades(),c.holdoutMeanNetBps())).toList();
    }

}
