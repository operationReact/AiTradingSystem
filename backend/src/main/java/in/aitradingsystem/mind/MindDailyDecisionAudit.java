package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * Read-only end-of-session directional markout, not a fill or a trade replay.
 * Caller must supply authenticated immutable signal receipts and source-verified
 * regular-session candles. No data acquisition, ranking, orders or persistence.
 */
public final class MindDailyDecisionAudit {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private static final MathContext MC=MathContext.DECIMAL128;
    private static final BigDecimal BPS=BigDecimal.valueOf(10000);
    public enum Status { NOT_MATURE, INVALID_RECEIPT, INCOMPLETE_DATA, NO_LATER_MARK, MEASURED }
    public record Receipt(UUID signalId,long instrumentId,UUID catalogueVersion,String symbol,
            String strategyId,Direction direction,Instant candleAt,Instant evaluatedAt,Instant recordedAt,
            Instant expiresAt,BigDecimal referencePrice){}
    public record Reading(Status status,UUID signalId,Instant firstLaterMarkAt,BigDecimal firstLaterMark,
            BigDecimal closePrice,BigDecimal sessionOpenToCloseBps,BigDecimal signedLaterMarkToCloseBps,
            boolean markBeforeExpiry){}
    public Reading assess(Receipt r,LocalDate day,List<MarketCandle> bars,Instant asOf){
        if(r==null||day==null||asOf==null)return empty(Status.INVALID_RECEIPT,r);
        Instant open=day.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
        Instant close=day.atTime(LocalTime.of(15,30)).atZone(INDIA).toInstant();
        if(r.signalId()==null||r.instrumentId()<1||r.catalogueVersion()==null||r.symbol()==null
                ||r.strategyId()==null||!r.strategyId().matches("STR-[0-9]{3}")||r.direction()==null
                ||r.candleAt()==null||r.evaluatedAt()==null||r.recordedAt()==null||r.expiresAt()==null
                ||r.referencePrice()==null||r.referencePrice().signum()<=0
                ||r.candleAt().isBefore(open)||!r.candleAt().isBefore(close)
                ||r.candleAt().getNano()!=0||(r.candleAt().getEpochSecond()-open.getEpochSecond())%300!=0
                ||r.evaluatedAt().isBefore(r.candleAt().plusSeconds(300))
                ||r.recordedAt().isBefore(r.evaluatedAt())||!r.recordedAt().isBefore(r.expiresAt())
                ||!r.expiresAt().equals(r.candleAt().plusSeconds(600))||!r.recordedAt().isBefore(close))
            return empty(Status.INVALID_RECEIPT,r);
        if(asOf.isBefore(close))return empty(Status.NOT_MATURE,r);
        if(bars==null||bars.size()!=75)return empty(Status.INCOMPLETE_DATA,r);
        MarketCandle firstLater=null;
        for(int i=0;i<75;i++){
            var b=bars.get(i);
            if(b==null||b.instrumentId()!=r.instrumentId()||!r.catalogueVersion().equals(b.catalogueVersion())
                    ||!r.symbol().equals(b.tradingSymbol())||!"NSE".equals(b.exchange())||!"FIVE_MINUTE".equals(b.interval())
                    ||!open.plusSeconds(i*300L).equals(b.candleTime())||b.source()==null||b.source().isBlank()
                    ||b.fetchedAt()==null||b.fetchedAt().isAfter(asOf)||b.fetchedAt().isBefore(b.candleTime().plusSeconds(300))
                    ||b.volume()<=0||!validPrices(b))return empty(Status.INCOMPLETE_DATA,r);
            // No credit for the already-open bar, or for a mark simultaneous with persistence.
            if(firstLater==null&&b.candleTime().isAfter(r.recordedAt()))firstLater=b;
        }
        if(firstLater==null)return empty(Status.NO_LATER_MARK,r);
        var end=bars.getLast().close();
        var directional=bps(firstLater.open(),end);
        if(r.direction()==Direction.SHORT)directional=directional.negate();
        return new Reading(Status.MEASURED,r.signalId(),firstLater.candleTime(),firstLater.open(),end,
                bps(bars.getFirst().open(),end),directional,firstLater.candleTime().isBefore(r.expiresAt()));
    }
    private static boolean validPrices(MarketCandle b){
        return b.open()!=null&&b.high()!=null&&b.low()!=null&&b.close()!=null&&b.low().signum()>0
                &&b.high().compareTo(b.low())>=0&&b.open().compareTo(b.low())>=0&&b.open().compareTo(b.high())<=0
                &&b.close().compareTo(b.low())>=0&&b.close().compareTo(b.high())<=0;
    }
    private static BigDecimal bps(BigDecimal a,BigDecimal b){
        return b.subtract(a).multiply(BPS).divide(a,MC);
    }
    private static Reading empty(Status s,Receipt r){
        return new Reading(s,r==null?null:r.signalId(),null,null,null,null,null,false);
    }
}
