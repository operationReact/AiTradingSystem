package in.aitradingsystem.marketdata;

import in.aitradingsystem.scanner.ScanContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Canonical shared storage through the existing repository, never through private owner archives. */
@Service
public class MindCanonicalCandleStore {
    public record Receipt(int inserted,int unchanged,int withheld) {}
    private final MarketDataRepository market;
    private final GoldenSourceRightsRepository rights;
    private final Clock clock;
    public MindCanonicalCandleStore(MarketDataRepository market,GoldenSourceRightsRepository rights,Clock clock){
        this.market=market;this.rights=rights;this.clock=clock;
    }
    private boolean permitted(BrokerCapabilityRegistry.Broker broker,Instant now){
        return rights.isPermitted(broker.name(),"live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
                &&rights.isPermitted(broker.name(),"live_equity",GoldenSourceRightsRepository.Use.RAW_RETENTION,now);
    }
    @Transactional
    public Receipt record(BrokerCapabilityRegistry.Broker broker,ScanContext context){
        var rows=context.candles();Instant now=clock.instant();
        if(broker==null||!permitted(broker,now))return new Receipt(0,0,rows.size());
        if(rows.isEmpty()||rows.size()>75||!"NSE".equals(context.exchange())
                ||!"FIVE_MINUTE".equals(context.interval())||context.evaluatedAt().isAfter(now)
                ||!CandleSeriesValidator.validate(rows,context.evaluatedAt(),null).valid())
            throw new IllegalArgumentException("Invalid canonical candle prefix");
        var first=rows.getFirst();
        var day=first.candleTime().atZone(ZoneId.of("Asia/Kolkata")).toLocalDate();
        var open=day.atTime(9,15).atZone(ZoneId.of("Asia/Kolkata")).toInstant();
        String source=broker.name()+"_FINALIZED_MINUTE_AGGREGATE";
        for(int i=0;i<rows.size();i++){
            var c=rows.get(i);
            if(c.instrumentId()!=context.instrumentId()||!context.tradingSymbol().equals(c.tradingSymbol())
                ||!context.exchange().equals(c.exchange())||!context.interval().equals(c.interval())
                ||!first.symbolToken().equals(c.symbolToken())||first.catalogueVersion()==null
                ||!first.catalogueVersion().equals(c.catalogueVersion())||!source.equals(c.source())
                ||!open.plusSeconds(300L*i).equals(c.candleTime())||c.candleTime().plusSeconds(300).isAfter(context.evaluatedAt())
                ||c.fetchedAt()==null||c.fetchedAt().isAfter(context.evaluatedAt())||c.volume()<=0
                ||c.high().compareTo(c.low())<0||c.high().compareTo(c.open())<0||c.high().compareTo(c.close())<0
                ||c.low().compareTo(c.open())>0||c.low().compareTo(c.close())>0)
                throw new IllegalArgumentException("Canonical candle identity or chronology mismatch");
            for(var value:java.util.List.of(c.open(),c.high(),c.low(),c.close()))
                if(value.setScale(6,java.math.RoundingMode.UNNECESSARY).precision()>20)
                    throw new IllegalArgumentException("Unrepresentable canonical price");
        }
        int inserted=market.persistCanonicalLivePrefix(rows);
        if(!permitted(broker,clock.instant()))throw new IllegalStateException("Canonical retention rights changed");
        return new Receipt(inserted,rows.size()-inserted,0);
    }
}
