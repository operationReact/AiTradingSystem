package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.scanner.MindEnrichmentPriority;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static in.aitradingsystem.provider.trendlyne.TrendlyneCandidateIdentityPreview.State.*;

class TrendlyneCandidateIdentityPreviewTest {
    private static final Instant NOW=Instant.parse("2026-12-16T05:00:00Z");
    private final UUID version=UUID.randomUUID();
    private final ObjectMapper json=new ObjectMapper();
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final TrendlyneCategoryResearchService categories=mock(TrendlyneCategoryResearchService.class);
    private final TrendlyneCandidateIdentityPreview service=new TrendlyneCandidateIdentityPreview(instruments,categories);

    private MindEnrichmentPriority.Snapshot snapshot(MindEnrichmentPriority.Candidate... candidates){
        return new MindEnrichmentPriority.Snapshot(NOW,NOW.minusSeconds(300),candidates.length,
                candidates.length,0,candidates.length,0,List.of(candidates));
    }
    private Instrument instrument(long id,String exchange,String segment,String symbol){
        return new Instrument(id,segment,exchange,"1",symbol,"Test","EQ",null,null,1,
                new BigDecimal("0.05"),version);
    }
    private TrendlyneCategoryResearchService.Receipt receipt(Instant at,boolean partial,String... names){
        var rows=json.createArrayNode();
        for(String name:names)rows.addObject().put("nse_code","TEST").put("bse_code","500000").put("name",name);
        return new TrendlyneCategoryResearchService.Receipt("CATEGORY_DATA_RECEIVED",
                TrendlyneCategoryResearchService.Category.ENTITY_SEARCH,at,partial,true,Map.of(),Map.of("entities",rows));
    }
    @Test void existingDiscoveryIsAReviewHintNotAutomaticApproval(){
        var s=snapshot(new MindEnrichmentPriority.Candidate(1,"TEST-EQ",3));
        when(instruments.activeInstrumentsByIds(java.util.Set.of(1L))).thenReturn(Map.of(1L,instrument(1,"NSE","NSE_CM","TEST-EQ")));
        when(categories.cachedEntitySearches()).thenReturn(List.of(receipt(NOW.minusSeconds(1),false,"Test")));
        var result=service.preview(s).candidates().getFirst();
        assertEquals(SYMBOL_MATCH_REVIEW_REQUIRED,result.state());
        assertEquals("TEST",result.proposedProviderCode());
        assertEquals(version,result.catalogueVersion());
        verify(categories).cachedEntitySearches();
        verifyNoMoreInteractions(categories);
    }
    @Test void missingExpiredFutureAndPartialDiscoveryDoNotMap(){
        var s=snapshot(new MindEnrichmentPriority.Candidate(1,"TEST-EQ",3));
        var active=Map.of(1L,instrument(1,"NSE","NSE_CM","TEST-EQ"));
        for(var r:List.of(receipt(NOW.minusSeconds(300),false,"Test"),
                receipt(NOW.plusSeconds(1),false,"Test"),receipt(NOW.minusSeconds(1),true,"Test"))){
            var c=TrendlyneCandidateIdentityPreview.match(s,active,List.of(r)).candidates().getFirst();
            assertEquals(NO_CACHED_EVIDENCE,c.state());
            assertNull(c.proposedProviderCode());
        }
    }
    @Test void conflictingProviderRowsOrDuplicateActiveCandidatesAreAmbiguous(){
        var s=snapshot(new MindEnrichmentPriority.Candidate(1,"TEST-EQ",3));
        var r=receipt(NOW.minusSeconds(1),false,"Test","Other");
        var c=TrendlyneCandidateIdentityPreview.match(s,Map.of(1L,instrument(1,"NSE","NSE_CM","TEST-EQ")),List.of(r)).candidates().getFirst();
        assertEquals(AMBIGUOUS,c.state());
        assertNull(c.proposedProviderCode());
        var both=snapshot(new MindEnrichmentPriority.Candidate(1,"TEST-EQ",3),new MindEnrichmentPriority.Candidate(2,"TEST-EQ",2));
        var readings=TrendlyneCandidateIdentityPreview.match(both,Map.of(1L,instrument(1,"NSE","NSE_CM","TEST-EQ"),
                2L,instrument(2,"NSE","NSE_CM","TEST-EQ")),List.of(receipt(NOW.minusSeconds(1),false,"Test")));
        assertTrue(readings.candidates().stream().allMatch(x->x.state()==AMBIGUOUS));
    }
    @Test void mismatchedCatalogueIdentityAndNonEquityAreNotMapped(){
        var s=snapshot(new MindEnrichmentPriority.Candidate(1,"TEST-EQ",3));
        for(var i:List.of(instrument(1,"BSE","BSE_CM","TEST-EQ"),instrument(1,"NSE","NSE_CM","OTHER-EQ"),
                instrument(2,"NSE","NSE_CM","TEST-EQ"))){
            assertEquals(INSTRUMENT_UNAVAILABLE,TrendlyneCandidateIdentityPreview.match(s,Map.of(1L,i),
                    List.of(receipt(NOW.minusSeconds(1),false,"Test"))).candidates().getFirst().state());
        }
        assertTrue(service.preview(snapshot()).candidates().isEmpty());
        verifyNoInteractions(instruments,categories);
    }
}
