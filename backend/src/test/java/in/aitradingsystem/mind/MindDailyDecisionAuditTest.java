package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.mind.MindDailyDecisionAudit.Status.*;

class MindDailyDecisionAuditTest {
    private static final LocalDate DAY=LocalDate.of(2026,12,16);
    private static final Instant OPEN=Instant.parse("2026-12-16T03:45:00Z");
    private static final Instant CLOSE=OPEN.plusSeconds(75*300L);
    private final UUID catalogue=UUID.randomUUID(),signal=UUID.randomUUID();
    private final MindDailyDecisionAudit audit=new MindDailyDecisionAudit();
    private static BigDecimal bd(long n){return BigDecimal.valueOf(n);}
    private List<MarketCandle> bars(){
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<75;i++){
            var at=OPEN.plusSeconds(i*300L);
            // Most gains occurred before the receipt; later price is flat.
            var p=bd(i==0?100:110);
            bars.add(new MarketCandle(i+1,1,"NSE","TEST-EQ","1",catalogue,"FIVE_MINUTE",at,
                    p,p,p,p,100,"fixture",at.plusSeconds(300)));
        }
        return bars;
    }
    private MindDailyDecisionAudit.Receipt receipt(Direction dir,int candle,int delay){
        var at=OPEN.plusSeconds(candle*300L);
        return new MindDailyDecisionAudit.Receipt(signal,1,catalogue,"TEST-EQ","STR-002",dir,
                at,at.plusSeconds(300),at.plusSeconds(300+delay),at.plusSeconds(600),bd(110));
    }
    @Test void fullDayWinnerDoesNotGiveHindsightCredit(){
        var r=audit.assess(receipt(Direction.LONG,1,1),DAY,bars(),CLOSE);
        assertEquals(MEASURED,r.status());
        assertEquals(OPEN.plusSeconds(900),r.firstLaterMarkAt());
        assertEquals(0,bd(1000).compareTo(r.sessionOpenToCloseBps()));
        assertEquals(0,r.signedLaterMarkToCloseBps().signum());
        assertFalse(r.markBeforeExpiry());
    }
    @Test void longAndShortHaveOppositeDirectionalMarkouts(){
        var b=bars();var old=b.getLast();
        b.set(74,new MarketCandle(old.id(),old.instrumentId(),old.exchange(),old.tradingSymbol(),old.symbolToken(),
                old.catalogueVersion(),old.interval(),old.candleTime(),bd(110),bd(121),bd(110),bd(121),
                old.volume(),old.source(),old.fetchedAt()));
        var a=audit.assess(receipt(Direction.LONG,1,1),DAY,b,CLOSE);
        var s=audit.assess(receipt(Direction.SHORT,1,1),DAY,b,CLOSE);
        assertEquals(MEASURED,a.status());assertEquals(MEASURED,s.status());
        assertEquals(0,bd(1000).compareTo(a.signedLaterMarkToCloseBps()));
        assertEquals(0,bd(-1000).compareTo(s.signedLaterMarkToCloseBps()));
    }
    @Test void rejectsIncompleteFutureOrUnmatureData(){
        var r=receipt(Direction.LONG,1,1);var b=bars();
        assertEquals(NOT_MATURE,audit.assess(r,DAY,b,CLOSE.minusSeconds(1)).status());
        assertEquals(INCOMPLETE_DATA,audit.assess(r,DAY,b.subList(0,74),CLOSE).status());
        var old=b.getLast();
        b.set(74,new MarketCandle(old.id(),old.instrumentId(),old.exchange(),old.tradingSymbol(),old.symbolToken(),
                old.catalogueVersion(),old.interval(),old.candleTime(),old.open(),old.high(),old.low(),old.close(),
                old.volume(),old.source(),CLOSE.plusSeconds(1)));
        assertEquals(INCOMPLETE_DATA,audit.assess(r,DAY,b,CLOSE).status());
    }
    @Test void lateOrExpiredReceiptsCannotClaimAnOpportunity(){
        assertEquals(INVALID_RECEIPT,audit.assess(receipt(Direction.LONG,1,300),DAY,bars(),CLOSE).status());
        assertEquals(MEASURED,audit.assess(receipt(Direction.LONG,72,1),DAY,bars(),CLOSE).status());
        assertEquals(NO_LATER_MARK,audit.assess(receipt(Direction.LONG,73,1),DAY,bars(),CLOSE).status());
        assertEquals(INVALID_RECEIPT,audit.assess(receipt(Direction.LONG,74,0),DAY,bars(),CLOSE).status());
    }
}
