package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.instrument.GoldenListingIdentityRepository;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.scanner.MindEnrichmentPriority;
import in.aitradingsystem.scanner.MindLiveRuntime;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrendlyneVerifiedEnrichmentWorkerTest {
    private static final Instant NOW=Instant.parse("2026-12-16T05:01:00Z");
    private static final Instant BAR=NOW.minusSeconds(360);
    private final UUID version=UUID.randomUUID();
    private final MindLiveRuntime runtime=mock(MindLiveRuntime.class);
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final GoldenListingIdentityRepository identities=mock(GoldenListingIdentityRepository.class);
    private final GoldenSourceRightsRepository rights=mock(GoldenSourceRightsRepository.class);
    private final TrendlyneMindResearchService research=mock(TrendlyneMindResearchService.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final TrendlyneVerifiedEnrichmentWorker worker=worker(true);
    private TrendlyneVerifiedEnrichmentWorker worker(boolean enabled){
        return new TrendlyneVerifiedEnrichmentWorker(enabled,runtime,instruments,identities,rights,research,
            calendar,Clock.fixed(NOW,ZoneOffset.UTC));
    }
    @AfterEach void close(){worker.close();}
    private void permitted(){
        when(calendar.isInsideCashSession(NOW)).thenReturn(true);
        when(rights.isPermitted("TRENDLYNE","stock_parameters",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,NOW)).thenReturn(true);
        when(rights.isPermitted("TRENDLYNE","stock_parameters",GoldenSourceRightsRepository.Use.RAW_RETENTION,NOW)).thenReturn(true);
    }
    private MindEnrichmentPriority.Snapshot snapshot(Instant bar, MindEnrichmentPriority.Candidate... candidates){
        return new MindEnrichmentPriority.Snapshot(NOW,bar,candidates.length,candidates.length,0,candidates.length,0,List.of(candidates));
    }
    private Instrument instrument(long id,String symbol){
        return new Instrument(id,"NSE_CM","NSE","123",symbol,"Test","EQ",null,null,1,
            new BigDecimal("0.05"),version);
    }
    @Test void disabledClosedOrUnverifiedSourcesNeverAccessScannerOrProvider(){
        try {
            var disabled=worker(false);
            disabled.runOnce();disabled.schedule();disabled.close();
            assertEquals("DISABLED",disabled.status().state());
            worker.runOnce();
            assertEquals("MARKET_CLOSED",worker.status().state());
            when(calendar.isInsideCashSession(NOW)).thenReturn(true);
            worker.runOnce();
            assertEquals("SOURCE_USE_UNVERIFIED",worker.status().state());
            verifyNoInteractions(runtime,instruments,identities,research);
        } finally {worker.close();}
    }
    @Test void staleBarOrMissingCandidatesDoNotEnrich(){
        permitted();
        when(runtime.enrichmentPriority(200)).thenReturn(snapshot(NOW.minusSeconds(600),new MindEnrichmentPriority.Candidate(1,"TEST-EQ",1)));
        worker.runOnce();
        assertEquals("NO_FRESH_BAR",worker.status().state());
        when(runtime.enrichmentPriority(200)).thenReturn(snapshot(BAR));
        worker.runOnce();
        assertEquals("NO_CANDIDATES",worker.status().state());
        verifyNoInteractions(instruments,identities,research);
    }
    @Test void unresolvedListingDoesNotSpendQuota(){
        permitted();
        when(runtime.enrichmentPriority(200)).thenReturn(snapshot(BAR,new MindEnrichmentPriority.Candidate(1,"TEST-EQ",1)));
        when(instruments.activeInstrumentsByIds(Set.of(1L))).thenReturn(Map.of(1L,instrument(1,"TEST-EQ")));
        when(identities.resolveTrendlyneAliasesAsOf(anyList(),eq(NOW))).thenReturn(Map.of());
        worker.runOnce();
        assertEquals("NO_VERIFIED_IDENTITIES",worker.status().state());
        verifyNoInteractions(research);
    }
    @Test void onlyCanonicalBindingsReachExistingResearchGatewayOncePerBar(){
        permitted();
        var s=snapshot(BAR,new MindEnrichmentPriority.Candidate(1,"TEST-EQ",2),
            new MindEnrichmentPriority.Candidate(2,"OTHER-EQ",1));
        when(runtime.enrichmentPriority(200)).thenReturn(s);
        when(instruments.activeInstrumentsByIds(Set.of(1L,2L))).thenReturn(Map.of(1L,instrument(1,"TEST-EQ"),2L,instrument(2,"OTHER-EQ")));
        UUID listing=UUID.randomUUID();
        when(identities.resolveTrendlyneAliasesAsOf(anyList(),eq(NOW))).thenReturn(Map.of(1L,listing));
        when(instruments.activeInstrumentsByIds(Set.of(1L))).thenReturn(Map.of(1L,instrument(1,"TEST-EQ")));
        when(research.researchVerifiedCandidates(s,Map.of(1L,"TEST"),TrendlyneVerifiedEnrichmentWorker.RESEARCH_METRICS)).thenReturn(
            new TrendlyneMindResearchService.Receipt("NORMALIZED",NOW,2,1,1,
                List.of(new TrendlyneMindResearchService.Observation("TEST","roea",BigDecimal.TEN),
                    new TrendlyneMindResearchService.Observation("TEST","pettm",BigDecimal.ONE),
                    new TrendlyneMindResearchService.Observation("TEST","currentprice",BigDecimal.ONE)),8,5,0));
        worker.runOnce();
        worker.runOnce();
        assertEquals("NORMALIZED",worker.status().state());
        assertEquals(2,worker.status().candidates());
        assertEquals(1,worker.status().mapped());
        assertEquals(2,worker.status().receivedMetrics());
        assertEquals(6,worker.status().missingMetrics());
        var evidence=worker.researchSnapshot();
        assertEquals(NOW,evidence.acquiredAt());
        assertEquals(BAR,evidence.candidateBarAt());
        assertEquals(2,evidence.observations().size());
        assertEquals("pettm",evidence.observations().get(1).parameter());
        assertFalse(evidence.observations().stream().anyMatch(o->"currentprice".equals(o.parameter())));
        var observation=evidence.observations().getFirst();
        assertEquals(1L,observation.instrumentId());
        assertEquals(version,observation.catalogueVersion());
        assertEquals(listing,observation.listingId());
        assertEquals(BigDecimal.TEN,observation.value());
        when(rights.isPermitted("TRENDLYNE","stock_parameters",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,NOW)).thenReturn(false);
        assertTrue(worker.researchSnapshot().observations().isEmpty());
        verify(research,times(1)).researchVerifiedCandidates(s,Map.of(1L,"TEST"),TrendlyneVerifiedEnrichmentWorker.RESEARCH_METRICS);
    }
    @Test void rotatesVerifiedListingsWithoutChangingBatchSizeOrCoverageCounts(){
        var candidates=java.util.stream.IntStream.rangeClosed(1,25)
            .mapToObj(i->new MindEnrichmentPriority.Candidate(i,"TEST"+i+"-EQ",26-i)).toList();
        var s=snapshot(BAR,candidates.toArray(MindEnrichmentPriority.Candidate[]::new));
        var bindings=new java.util.HashMap<Long,UUID>();
        var codes=new java.util.HashMap<Long,String>();
        for(long id=1;id<=25;id++){bindings.put(id,UUID.randomUUID());codes.put(id,"TEST"+id);}
        var attempts=new java.util.HashMap<UUID,Instant>();
        var all=new java.util.HashSet<String>();
        for(int step=0;step<3;step++){
            var p=TrendlyneVerifiedEnrichmentWorker.prioritize(s,bindings,attempts);
            assertEquals(s.candidates().size(),p.candidates().size());
            assertEquals(s.eligibleStocks(),p.eligibleStocks());
            var batch=TrendlyneMindEnrichmentPlan.preview(p,codes,
                TrendlyneVerifiedEnrichmentWorker.RESEARCH_METRICS,List.of(),
                new TrendlyneRequestPlanner.Budget(1,1,0)).batches().getFirst();
            assertEquals(10,batch.stocks().size());
            if(step<2)assertTrue(batch.stocks().stream().noneMatch(all::contains));
            if(step==2)assertEquals(5,batch.stocks().stream().filter(x->!all.contains(x)).count());
            all.addAll(batch.stocks());
            for(var entry:codes.entrySet())if(batch.stocks().contains(entry.getValue()))
                attempts.put(bindings.get(entry.getKey()),BAR.plusSeconds(step*300L));
        }
        assertEquals(25,all.size());
        assertEquals(s.candidates(),TrendlyneVerifiedEnrichmentWorker.prioritize(s,Map.of(),Map.of()).candidates());
    }

    @Test void metricProfileFitsOneProviderRequestAndExcludesLivePrice(){
        var metrics=TrendlyneVerifiedEnrichmentWorker.RESEARCH_METRICS;
        assertEquals(List.of("roea","pettm","pbva","tldurabilitymetric","sra","rsi","macd","macdsignal"),metrics);
        var codes=java.util.stream.IntStream.range(0,10).mapToObj(i->"TEST"+i).toList();
        var plan=TrendlyneRequestPlanner.plan(codes,metrics,new TrendlyneRequestPlanner.Budget(1,1,0));
        assertEquals(1,plan.totalRequired());
        assertEquals(1,plan.batches().size());
        assertEquals(80,plan.batches().getFirst().stocks().size()*plan.batches().getFirst().parameters().size());
    }
    @Test void duplicateCodesAreNotAssignedToTwoCandidates(){
        permitted();
        var s=snapshot(BAR,new MindEnrichmentPriority.Candidate(1,"TEST-EQ",2),
            new MindEnrichmentPriority.Candidate(2,"TEST-EQ",1));
        when(runtime.enrichmentPriority(200)).thenReturn(s);
        when(instruments.activeInstrumentsByIds(Set.of(1L,2L))).thenReturn(Map.of(1L,instrument(1,"TEST-EQ"),2L,instrument(2,"TEST-EQ")));
        when(identities.resolveTrendlyneAliasesAsOf(List.of(),NOW)).thenReturn(Map.of());
        worker.runOnce();
        assertEquals("NO_VERIFIED_IDENTITIES",worker.status().state());
        verify(identities).resolveTrendlyneAliasesAsOf(List.of(),NOW);
        verifyNoInteractions(research);
    }
}
