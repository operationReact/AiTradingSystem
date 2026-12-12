package in.aitradingsystem.marketdata;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Local PostgreSQL fixtures only; never calls the real provider. */
class SharedUpstoxIntradaySessionStoreIT extends AbstractPostgresIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;
    private static final LocalDate DATE=LocalDate.of(2026,11,10);
    private static final Instant OPEN=Instant.parse("2026-11-10T03:45:00Z");
    private static final Instant FETCH=Instant.parse("2026-11-11T08:00:00Z");
    private static final String KEY="NSE_EQ|INE002A01018";
    private final String token=UUID.randomUUID().toString().replace("-","");
    private final UUID version=UUID.randomUUID();
    private final SharedUpstoxIntradaySessionReader reader=mock(SharedUpstoxIntradaySessionReader.class);

    private List<MarketCandle> rows(BigDecimal price,Instant fetchedAt) {
        return IntStream.range(0,75).mapToObj(j->new MarketCandle(0,1L,"NSE",
                "FIXTURE-EQ",token,version,"FIVE_MINUTE",OPEN.plusSeconds(j*300L),
                price,price,price,price,100,SharedFiveMinuteSessionValidator.SOURCE,fetchedAt)).toList();
    }
    private SharedUpstoxIntradaySessionStore store(List<MarketCandle> rows) {
        when(reader.prepare(1L,KEY,DATE)).thenReturn(rows);
        return new SharedUpstoxIntradaySessionStore(jdbc,tx,reader);
    }
    private int count() {
        return jdbc.queryForObject("SELECT count(*) FROM market_candle WHERE symbol_token=?",Integer.class,token);
    }
    private void existing(int index,BigDecimal price,String source) {
        jdbc.update("""
            INSERT INTO market_candle(instrument_id,exchange,trading_symbol,symbol_token,catalogue_version,
                interval,candle_time,open_price,high_price,low_price,close_price,volume,source,fetched_at)
            VALUES (1,'NSE','FIXTURE-EQ',?,?,'FIVE_MINUTE',?,?,?,?,?,100,?,?)
            """,token,version,OffsetDateTime.ofInstant(OPEN.plusSeconds(index*300L),ZoneOffset.UTC),
            price,price,price,price,source,OffsetDateTime.ofInstant(FETCH,ZoneOffset.UTC));
    }

    @Test void exactRetryDoesNotOverwriteOriginalObservationTime() {
        var first=store(rows(BigDecimal.valueOf(100),FETCH)).importSession(1,KEY,DATE);
        assertEquals(new SharedUpstoxIntradaySessionStore.Receipt(75,0),first);
        var retry=store(rows(BigDecimal.valueOf(100),FETCH.plusSeconds(3600))).importSession(1,KEY,DATE);
        assertEquals(new SharedUpstoxIntradaySessionStore.Receipt(0,75),retry);
        assertEquals(75,count());
        assertEquals(FETCH,jdbc.queryForObject("SELECT max(fetched_at) FROM market_candle WHERE symbol_token=?",
                OffsetDateTime.class,token).toInstant());
    }
    @Test void lateConflictingPriceRollsBackAllEarlierInserts() {
        existing(74,BigDecimal.valueOf(101),SharedFiveMinuteSessionValidator.SOURCE);
        assertThrows(MarketDataException.class,()->store(rows(BigDecimal.valueOf(100),FETCH)).importSession(1,KEY,DATE));
        assertEquals(1,count());
        assertEquals(0,BigDecimal.valueOf(101).compareTo(jdbc.queryForObject(
                "SELECT close_price FROM market_candle WHERE symbol_token=?",BigDecimal.class,token)));
    }
    @Test void existingOtherProviderIsNeverOverwritten() {
        existing(74,BigDecimal.valueOf(100),"ANGEL_ONE_SMARTAPI");
        assertThrows(MarketDataException.class,()->store(rows(BigDecimal.valueOf(100),FETCH)).importSession(1,KEY,DATE));
        assertEquals(1,count());
        assertEquals("ANGEL_ONE_SMARTAPI",jdbc.queryForObject(
                "SELECT source FROM market_candle WHERE symbol_token=?",String.class,token));
    }
    @Test void partialIdenticalSessionCanCompleteWithoutReplacement() {
        existing(74,BigDecimal.valueOf(100),SharedFiveMinuteSessionValidator.SOURCE);
        var receipt=store(rows(BigDecimal.valueOf(100),FETCH.plusSeconds(60))).importSession(1,KEY,DATE);
        assertEquals(new SharedUpstoxIntradaySessionStore.Receipt(74,1),receipt);
        assertEquals(75,count());
    }
    @Test void rightsFailureBeforeCommitRollsBackSession() {
        doNothing().doThrow(new MarketDataException("TEST_RIGHTS_REVOKED","fixture"))
                .when(reader).requireRights();
        assertThrows(MarketDataException.class,()->store(rows(BigDecimal.valueOf(100),FETCH)).importSession(1,KEY,DATE));
        assertEquals(0,count());
    }
    @Autowired MarketDataRepository legacy;

    @Test void legacyChunkCannotReplaceSharedCandleOrAdvanceCheckpoint() {
        existing(74,BigDecimal.valueOf(100),SharedFiveMinuteSessionValidator.SOURCE);
        UUID run=UUID.randomUUID();
        legacy.createRun(run,1L,"NSE","FIXTURE-EQ",token,version,"FIVE_MINUTE",DATE,DATE);
        var legacyRows=rows(BigDecimal.valueOf(101),FETCH.plusSeconds(60)).stream()
                .map(c->new MarketCandle(0,c.instrumentId(),c.exchange(),c.tradingSymbol(),
                        c.symbolToken(),c.catalogueVersion(),c.interval(),c.candleTime(),
                        c.open(),c.high(),c.low(),c.close(),c.volume(),"ANGEL_ONE_SMARTAPI",c.fetchedAt()))
                .toList();
        var failure=assertThrows(MarketDataException.class,
                ()->legacy.persistChunk(run,DATE,DATE,DATE.plusDays(1),legacyRows));
        assertEquals("SHARED_CANDLE_CONFLICT",failure.code());
        assertEquals(1,count());
        assertEquals(SharedFiveMinuteSessionValidator.SOURCE,jdbc.queryForObject(
                "SELECT source FROM market_candle WHERE symbol_token=?",String.class,token));
        assertEquals(DATE,legacy.requireRun(run).nextFromDate());
        assertEquals(0,legacy.requireRun(run).chunksCompleted());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM candle_backfill_checkpoint WHERE run_id=?",
                Integer.class,run));
    }
    @Test void legacyFiveMinuteRowsStillSupportLegacyRefresh() {
        existing(74,BigDecimal.valueOf(100),"ANGEL_ONE_SMARTAPI");
        UUID run=UUID.randomUUID();
        legacy.createRun(run,1L,"NSE","FIXTURE-EQ",token,version,"FIVE_MINUTE",DATE,DATE);
        var c=rows(BigDecimal.valueOf(101),FETCH.plusSeconds(60)).getLast();
        var update=new MarketCandle(0,c.instrumentId(),c.exchange(),c.tradingSymbol(),
                c.symbolToken(),c.catalogueVersion(),c.interval(),c.candleTime(),
                c.open(),c.high(),c.low(),c.close(),c.volume(),"ANGEL_ONE_SMARTAPI",c.fetchedAt());
        legacy.persistChunk(run,DATE,DATE,DATE.plusDays(1),List.of(update));
        assertEquals(1,count());
        assertEquals(0,BigDecimal.valueOf(101).compareTo(jdbc.queryForObject(
                "SELECT close_price FROM market_candle WHERE symbol_token=?",BigDecimal.class,token)));
        assertEquals(1,legacy.requireRun(run).chunksCompleted());
    }

    @Test void excessPricePrecisionCannotBeSilentlyRounded() {
        assertThrows(MarketDataException.class,()->store(rows(new BigDecimal("100.0000001"),FETCH)).importSession(1,KEY,DATE));
        assertEquals(0,count());
    }
}
