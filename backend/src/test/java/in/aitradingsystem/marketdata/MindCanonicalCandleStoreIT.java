package in.aitradingsystem.marketdata;

import in.aitradingsystem.scanner.ScanContext;
import in.aitradingsystem.support.AbstractPostgresIT;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindCanonicalCandleStoreIT extends AbstractPostgresIT {
    @Autowired MarketDataRepository market;
    @Autowired JdbcTemplate jdbc;
    private static final Instant OPEN=Instant.parse("2026-12-14T03:45:00Z");
    private static final Instant NOW=OPEN.plusSeconds(305);
    private static final Clock CLOCK=Clock.fixed(NOW,ZoneOffset.UTC);
    @Test void identicalCandleFromTwoAdaptersIsStoredOnceAndConflictNeverOverwrites(){
        var rights=mock(GoldenSourceRightsRepository.class);
        when(rights.isPermitted(anyString(),eq("live_equity"),any(),eq(NOW))).thenReturn(true);
        var store=new MindCanonicalCandleStore(market,rights,CLOCK);
        UUID catalogue=UUID.randomUUID();
        long id=1+(catalogue.getLeastSignificantBits()&Long.MAX_VALUE)%1_000_000_000L;
        String token="IT"+catalogue.toString().replace("-","").substring(0,24);
        String up="UPSTOX_FINALIZED_MINUTE_AGGREGATE", angel="ANGEL_ONE_FINALIZED_MINUTE_AGGREGATE";
        try{
            var first=store.record(BrokerCapabilityRegistry.Broker.UPSTOX,context(id,token,catalogue,up,100));
            assertEquals(1,first.inserted());
            assertEquals(0,store.record(BrokerCapabilityRegistry.Broker.UPSTOX,context(id,token,catalogue,up,100)).inserted());
            assertEquals(1,store.record(BrokerCapabilityRegistry.Broker.ANGEL_ONE,context(id,token,catalogue,angel,100)).unchanged());
            assertThrows(MarketDataException.class,()->store.record(BrokerCapabilityRegistry.Broker.ANGEL_ONE,context(id,token,catalogue,angel,101)));
            assertEquals(up,jdbc.queryForObject("SELECT source FROM market_candle WHERE symbol_token=?",String.class,token));
            assertEquals(100L,jdbc.queryForObject("SELECT volume FROM market_candle WHERE symbol_token=?",Long.class,token));
            when(rights.isPermitted(anyString(),eq("live_equity"),eq(GoldenSourceRightsRepository.Use.RAW_RETENTION),eq(NOW))).thenReturn(false);
            assertEquals(1,store.record(BrokerCapabilityRegistry.Broker.UPSTOX,context(id,token,catalogue,up,100)).withheld());
        }finally{jdbc.update("DELETE FROM market_candle WHERE symbol_token=?",token);}
    }
    private static ScanContext context(long id,String token,UUID catalogue,String source,long volume){
        var price=BigDecimal.valueOf(100);
        var bar=new MarketCandle(0,id,"NSE","TEST-EQ",token,catalogue,"FIVE_MINUTE",OPEN,price,price,price,price,volume,source,NOW);
        return new ScanContext(id,"TEST-EQ","NSE","FIVE_MINUTE",NOW,List.of(bar));
    }
}
