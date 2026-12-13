package in.aitradingsystem.scanner;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.instrument.GoldenListingIdentityRepository;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindLiveCurrentRosterTest {
    private static final Instant NOW=Instant.parse("2026-12-14T03:30:00Z");
    private static final UUID VERSION=UUID.randomUUID();
    private static final String DIGEST="a".repeat(64);

    @Test void onlyUniqueExactCurrentTokenAndSymbolMatchesAreAccepted() throws Exception {
        var source=new ObjectMapper().readTree("""
          [
            {"segment":"NSE_EQ","instrument_type":"EQ","instrument_key":"NSE_EQ|INE002A01018","exchange_token":"101","trading_symbol":"RELIANCE"},
            {"segment":"NSE_EQ","instrument_type":"EQ","instrument_key":"NSE_EQ|INE000A00001","exchange_token":"102","trading_symbol":"SECOND"},
            {"segment":"NSE_EQ","instrument_type":"EQ","instrument_key":"NSE_EQ|INE000A00002","exchange_token":"103","trading_symbol":"THIRD"},
            {"segment":"NSE_EQ","instrument_type":"EQ","instrument_key":"NSE_EQ|INE000A00002","exchange_token":"104","trading_symbol":"OTHER"},
            {"segment":"NSE_FO","instrument_type":"FUT","instrument_key":"NSE_FO|123","exchange_token":"123","trading_symbol":"FUTURE"}
          ]
          """);
        var catalogue=List.of(new MindLiveCurrentRoster.CatalogueRow(1,"101","RELIANCE-EQ",VERSION),
            new MindLiveCurrentRoster.CatalogueRow(2,"102","DIFFERENT-EQ",VERSION),
            new MindLiveCurrentRoster.CatalogueRow(3,"103","THIRD-EQ",VERSION));
        var roster=MindLiveCurrentRoster.match(source,catalogue,NOW.minusSeconds(3600),NOW,DIGEST);
        assertEquals(3,roster.eligible());
        assertEquals(1,roster.matched());
        assertEquals(2,roster.unmatched());
        assertEquals(1,roster.listings().get("NSE_EQ|INE002A01018").instrumentId());
        assertThrows(IllegalArgumentException.class,()->MindLiveCurrentRoster.match(
            source,catalogue,NOW.minusSeconds(4*86400),NOW,DIGEST));
    }

    @Test void duplicateCatalogueRowsAndDuplicateProviderKeysForSameIdAreExcluded() throws Exception {
        var source=new ObjectMapper().readTree("""
          [
            {"segment":"NSE_EQ","instrument_type":"EQ","instrument_key":"NSE_EQ|INE002A01018","exchange_token":"101","trading_symbol":"FIRST"},
            {"segment":"NSE_EQ","instrument_type":"EQ","instrument_key":"NSE_EQ|INE000A00001","exchange_token":"101","trading_symbol":"FIRST"},
            {"segment":"NSE_EQ","instrument_type":"EQ","instrument_key":"NSE_EQ|INE000A00002","exchange_token":"102","trading_symbol":"SECOND"},
            {"segment":"NSE_EQ","instrument_type":"EQ","instrument_key":"NSE_EQ|INE000A00003","exchange_token":"103","trading_symbol":"THIRD"}
          ]
          """);
        var rows=List.of(new MindLiveCurrentRoster.CatalogueRow(1,"101","FIRST-EQ",VERSION),
            new MindLiveCurrentRoster.CatalogueRow(2,"102","SECOND-EQ",VERSION),
            new MindLiveCurrentRoster.CatalogueRow(22,"102","SECOND-EQ",VERSION),
            new MindLiveCurrentRoster.CatalogueRow(3,"103","THIRD-EQ",VERSION));
        var roster=MindLiveCurrentRoster.match(source,rows,NOW,NOW,DIGEST);
        assertEquals(1,roster.matched());
        assertEquals(3,roster.listings().values().iterator().next().instrumentId());
    }

    @Test void exact500SelectionIsStableAndRejectsInsufficientCoverage(){
        var rows=new java.util.HashMap<String,in.aitradingsystem.marketdata.MindEquityDataSource.Listing>();
        for(int i=1;i<=501;i++){
            var key=String.format(java.util.Locale.ROOT,"NSE_EQ|IN%010d",i);
            rows.put(key,new in.aitradingsystem.marketdata.MindEquityDataSource.Listing(i,"S"+i+"-EQ",""+i,VERSION));
        }
        var selected=MindLiveRuntime.exactCohort(rows,500);
        assertEquals(500,selected.size());
        assertFalse(selected.containsKey("NSE_EQ|IN0000000501"));
        assertEquals(selected,MindLiveRuntime.exactCohort(new java.util.TreeMap<>(rows),500));
        assertThrows(IllegalArgumentException.class,()->MindLiveRuntime.exactCohort(rows,502));
        assertThrows(IllegalArgumentException.class,()->MindLiveRuntime.exactCohort(rows,0));
    }

    @Test void currentRosterCannotBypassSourceRightsGate(){
        var source=mock(UpstoxAnalyticsSource.class);
        when(source.enabled()).thenReturn(true);
        var rights=mock(GoldenSourceRightsRepository.class);
        var roster=mock(MindLiveCurrentRoster.class);
        var clock=Clock.fixed(NOW,ZoneOffset.UTC);
        var adapter=new in.aitradingsystem.provider.upstox.UpstoxMindDataAdapter(source,roster,
            mock(GoldenListingIdentityRepository.class),mock(InstrumentMasterService.class),clock);
        var gateway=new in.aitradingsystem.marketdata.MindMarketDataGateway(
            new in.aitradingsystem.marketdata.BrokerCapabilityRegistry(new org.springframework.mock.env.MockEnvironment()),
            rights,clock,List.of(adapter));
        var runtime=new MindLiveRuntime(gateway,mock(MarketSessionCalendar.class),clock,
            mock(in.aitradingsystem.mind.MindLiveResearchSignalStore.class),
            mock(in.aitradingsystem.marketdata.MindCanonicalCandleStore.class),true);
        assertThrows(IllegalStateException.class,()->runtime.startCurrent(Set.of()));
        verifyNoInteractions(roster);
        verify(rights).isPermitted("UPSTOX","live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,NOW);
    }
}
