package in.aitradingsystem.backtest;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.MindHistoryIngestionService;
import in.aitradingsystem.scanner.ScanContext;
import in.aitradingsystem.scanner.MindRegimeShadowSelection;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class MindPersistedRegimeShadowServiceTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final MindHistoryIngestionService ingestion=mock(MindHistoryIngestionService.class);
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
    private final MindPersistedRegimeShadowService service=new MindPersistedRegimeShadowService(jdbc,ingestion,instruments,mapper);
    private final UUID run=UUID.randomUUID(),catalogue=UUID.randomUUID();
    private static final Instant OPEN=Instant.parse("2026-12-16T03:45:00Z");
    private static final Instant AVAILABLE=Instant.parse("2026-12-15T10:00:00Z");

    private ScanContext context(UUID version){
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<13;i++){
            var at=OPEN.plusSeconds(300L*i);var price=BigDecimal.valueOf(100+i);
            bars.add(new MarketCandle(i+1,1,"NSE","TEST-EQ","1",version,"FIVE_MINUTE",at,
                    price,price,price,price,100,"fixture",at.plusSeconds(300)));
        }
        return new ScanContext(1,"TEST-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(3901),bars);
    }
    private void authorize(){
        when(ingestion.authorizes("owner")).thenReturn(true);
        when(instruments.requireActiveInstrument(1L)).thenReturn(new Instrument(1L,"NSE_CM","NSE","1",
                "TEST-EQ","Test","EQ",null,null,1,new BigDecimal("0.05"),catalogue));
    }
    private void stored(ScanContext c,MindPersistedRegimeShadowService.Stored row){
        when(jdbc.query(contains("r.owner_subject=? AND e.run_id=? AND e.instrument_id=?"),
                org.mockito.ArgumentMatchers.<RowMapper<MindPersistedRegimeShadowService.Stored>>any(),
                eq("owner"),eq(run),eq(1L),eq("TEST-EQ"),eq(catalogue),
                eq(java.sql.Timestamp.from(c.evaluatedAt())))).thenReturn(List.of(row));
    }
    @Test void boundedRankingEnforcesOwnerUniqueInstrumentsAndCausalCutoffBeforeReads(){
        var c=context(catalogue);
        assertThrows(SecurityException.class,()->service.compareRanked("other",run,c.evaluatedAt(),List.of(c)));
        authorize();
        assertThrows(IllegalArgumentException.class,()->service.compareRanked("owner",run,c.evaluatedAt(),List.of(c,c)));
        assertThrows(IllegalArgumentException.class,()->service.compareRanked("owner",run,c.evaluatedAt().plusSeconds(1),List.of(c)));
        assertThrows(IllegalArgumentException.class,()->service.compareRanked("owner",run,c.evaluatedAt(),java.util.Collections.nCopies(51,c)));
        verifyNoInteractions(jdbc);
        var empty=service.compareRanked("owner",run,c.evaluatedAt(),List.of());
        assertEquals(0,empty.requested());
        assertTrue(empty.ranking().ranked().isEmpty());
        var missing=service.compareRanked("owner",run,c.evaluatedAt(),List.of(c));
        assertEquals(1,missing.requested());
        assertEquals(1,missing.unavailable());
        assertEquals(0,missing.noMatch());
        assertTrue(missing.ranking().ranked().isEmpty());
        assertFalse(missing.ranking().orderDispatchAuthorized());
    }

    @Test void unauthorizedOrChangedCatalogueNeverReadsPrivateEvidence(){
        assertThrows(SecurityException.class,()->service.compare("other",run,context(catalogue)));
        authorize();
        assertTrue(service.compare("owner",run,context(UUID.randomUUID())).isEmpty());
        verifyNoInteractions(jdbc);
    }
    @Test void missingMalformedOrFutureEvidenceFailsClosed(){
        authorize();var c=context(catalogue);
        assertTrue(service.compare("owner",run,c).isEmpty());
        stored(c,new MindPersistedRegimeShadowService.Stored("a".repeat(40),AVAILABLE,"not json"));
        assertTrue(service.compare("owner",run,c).isEmpty());
        stored(c,new MindPersistedRegimeShadowService.Stored("a".repeat(40),c.evaluatedAt().plusSeconds(1),"{}"));
        assertTrue(service.compare("owner",run,c).isEmpty());
        stored(c,new MindPersistedRegimeShadowService.Stored("bad",AVAILABLE,"{}"));
        assertTrue(service.compare("owner",run,c).isEmpty());
    }
    @Test void completeStoredBatchIsDeserializedAndComparedWithoutPromotion() throws Exception {
        authorize();var c=context(catalogue);
        var zero=BigDecimal.ZERO;
        var metrics=new IntradayResearchBatchBacktestService.Metrics(0,0,0,0,zero,zero,zero,zero,zero,java.util.Optional.empty());
        var diagnostics=new IntradayReplayDiagnostics.Summary(0,0,0,0,0,null,null,null,zero,java.util.Map.of(),
                new IntradayEntryRegimeAttribution.Report(IntradayEntryRegimeAttribution.VERSION,java.util.Map.of()));
        var evaluations=new ArrayList<IntradayResearchBatchBacktestService.Evaluation>();
        for(var def:new in.aitradingsystem.scanner.IntradayDirectionalResearchScanner().definitions())
            for(var direction:def.directions())evaluations.add(new IntradayResearchBatchBacktestService.Evaluation(
                    def.strategyId(),direction,metrics,metrics,0,0,diagnostics,diagnostics));
        var batch=new IntradayResearchBatchBacktestService.Batch(
                IntradayResearchBatchBacktestService.Status.COMPLETE_UNCERTIFIED,"TEST-EQ",
                LocalDate.of(2025,10,7),LocalDate.of(2026,7,31),200,100,100,evaluations,"fixture");
        stored(c,new MindPersistedRegimeShadowService.Stored("a".repeat(40),AVAILABLE,mapper.writeValueAsString(batch)));
        var result=service.compare("owner",run,c).orElseThrow();
        assertEquals("a".repeat(40),result.historicalRevision());
        assertEquals(AVAILABLE,result.evidenceAvailableAt());
        assertEquals(MindRegimeShadowSelection.Status.COMPLETE_UNCERTIFIED,result.reading().status());
        assertEquals("UP_UNKNOWN",result.reading().regime());
        assertTrue(result.reading().candidates().isEmpty());
        assertTrue(result.opportunities().isEmpty());
        verify(jdbc).query(contains("e.state='COMPLETE_UNCERTIFIED'"),
                org.mockito.ArgumentMatchers.<RowMapper<MindPersistedRegimeShadowService.Stored>>any(),
                eq("owner"),eq(run),eq(1L),eq("TEST-EQ"),eq(catalogue),
                eq(java.sql.Timestamp.from(c.evaluatedAt())));
    }
    @Test void onlyNonConflictingPositiveMatchesNormalizeWithBoundedValidity(){
        var c=context(catalogue);
        var candidate=new MindRegimeShadowSelection.Candidate("STR-048",
                in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction.LONG,1,
                IntradayRegimeResearchShortlist.HoldoutStatus.POSITIVE_NET_UNCERTIFIED,
                BigDecimal.TEN,40,BigDecimal.ONE,20,
                in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Status.OBSERVATION,
                MindRegimeShadowSelection.Match.SHADOW_MATCH_UNCERTIFIED);
        var reading=new MindRegimeShadowSelection.Reading(MindRegimeShadowSelection.Status.COMPLETE_UNCERTIFIED,
                "UP_UNKNOWN",IntradayEntryRegimeAttribution.VERSION,List.of(candidate),
                MindRegimeShadowSelection.Posture.RESEARCH_ONLY_MATCH);
        var items=MindPersistedRegimeShadowService.normalize(c,reading,"a".repeat(40),AVAILABLE);
        assertEquals(1,items.size());
        var o=items.getFirst();
        assertEquals(in.aitradingsystem.mind.MindResearchOpportunity.Product.EQUITY,o.product());
        assertEquals(in.aitradingsystem.mind.MindResearchOpportunity.Horizon.INTRADAY,o.horizon());
        assertEquals(c.candles().getLast().candleTime().plusSeconds(600),o.validUntil());
        assertEquals(BigDecimal.ONE,o.holdoutMeanNetBps());
        assertTrue(o.validAt(c.evaluatedAt()));
        assertFalse(o.validAt(o.validUntil()));
        assertFalse(o.validAt(c.evaluatedAt().minusSeconds(1)));
        assertFalse(o.orderDispatchAuthorized());
        assertFalse(o.canAuthorizeCapital());
        var conflict=new MindRegimeShadowSelection.Reading(reading.status(),reading.regime(),reading.methodology(),
                reading.candidates(),MindRegimeShadowSelection.Posture.CONFLICTING_DIRECTIONS);
        assertTrue(MindPersistedRegimeShadowService.normalize(c,conflict,"a".repeat(40),AVAILABLE).isEmpty());
    }

}
