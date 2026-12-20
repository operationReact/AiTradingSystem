package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.BrokerCapabilityRegistry;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.scanner.ScanContext;
import in.aitradingsystem.scanner.MindLiveResearchEvaluator;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Durable immutable research events. This store never writes strategy_signal or any order table. */
@Service
public class MindLiveResearchSignalStore {
    public record Receipt(int inserted,int duplicate,int withheld) {}
    private final JdbcTemplate jdbc;
    private final GoldenSourceRightsRepository rights;
    private final Clock clock;
    private final String revision;
    public MindLiveResearchSignalStore(JdbcTemplate jdbc,GoldenSourceRightsRepository rights,Clock clock,
            @Value("${APP_BUILD_REVISION:UNKNOWN}") String revision){
        this.jdbc=jdbc;this.rights=rights;this.clock=clock;this.revision=revision;
    }
    private boolean permitted(BrokerCapabilityRegistry.Broker broker,Instant now){
        return rights.isPermitted(broker.name(),"live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
            && rights.isPermitted(broker.name(),"live_equity",GoldenSourceRightsRepository.Use.RAW_RETENTION,now);
    }
    @Transactional
    public Receipt record(BrokerCapabilityRegistry.Broker broker,String source,ScanContext context,
            MindLiveResearchEvaluator.Batch batch){
        var candidates=batch.results().stream().filter(x->x.outcome()==MindLiveResearchEvaluator.Outcome.OBSERVATION)
                .map(MindLiveResearchEvaluator.Result::signal).toList();
        if(candidates.isEmpty())return new Receipt(0,0,0);
        Instant now=clock.instant(),expires=batch.candleTime().plusSeconds(600);
        if(broker==null||!revision.matches("[a-f0-9]{40}")||!now.isBefore(expires)||!permitted(broker,now))
            return new Receipt(0,0,candidates.size());
        if(context.instrumentId()!=batch.instrumentId()||context.candles().isEmpty()
                ||!batch.candleTime().equals(context.candles().getLast().candleTime())
                ||context.evaluatedAt().isAfter(now)||context.evaluatedAt().isBefore(batch.candleTime().plusSeconds(300))
                ||!"NSE".equals(context.exchange())||!"FIVE_MINUTE".equals(context.interval()))
            throw new IllegalArgumentException("Invalid live signal context");
        var catalogue=context.candles().getFirst().catalogueVersion();
        if(catalogue==null||source==null||!source.matches("[A-Z0-9_]{3,80}"))
            throw new IllegalArgumentException("Invalid live source provenance");
        var digest=sourceDigest(context,source,catalogue);
        int inserted=0,duplicates=0;
        for(var signal:candidates){
            validateSignal(signal,context,batch.candleTime());
            String key=context.instrumentId()+"|"+catalogue+"|"+signal.strategyId()+"|"+signal.direction()
                    +"|"+context.interval()+"|"+batch.candleTime();
            UUID id=UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
            int rows=jdbc.update("""
                INSERT INTO mind_live_research_signal
                (signal_id,instrument_id,catalogue_version,exchange,trading_symbol,strategy_id,direction,
                 candle_interval,candle_at,evaluated_at,expires_at,reference_price,invalidation_price,target_price,
                 data_provider,source_tag,source_digest,evaluator_revision,signal_reasons,signal_context)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb)
                ON CONFLICT (instrument_id,catalogue_version,strategy_id,direction,candle_interval,candle_at) DO NOTHING
                """,id,context.instrumentId(),catalogue,context.exchange(),context.tradingSymbol(),signal.strategyId(),
                signal.direction().name(),context.interval(),utc(batch.candleTime()),utc(context.evaluatedAt()),
                utc(expires),signal.referencePrice(),signal.invalidationPrice(),signal.hypotheticalTarget(),
                broker.name(),source,digest,revision,json(signal.reasons()),json(SignalFeatures.of(context.candles())));
            if(rows==1)inserted++;
            else if(rows==0)duplicates++;
            else throw new IllegalStateException("Unexpected research signal insert result");
        }
        if(!permitted(broker,clock.instant()))throw new IllegalStateException("Signal retention rights changed");
        return new Receipt(inserted,duplicates,0);
    }
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON=new com.fasterxml.jackson.databind.ObjectMapper();
    /** Evidence is best-effort: a serialisation problem must never block recording the signal itself. */
    static String json(Object value){
        try{return JSON.writeValueAsString(value);}catch(Exception e){return null;}
    }
    private static void validateSignal(IntradayDirectionalResearchScanner.Signal signal,ScanContext ctx,Instant at){
        if(signal==null||signal.instrumentId()!=ctx.instrumentId()||!signal.tradingSymbol().equals(ctx.tradingSymbol())
                ||!signal.exchange().equals(ctx.exchange())||!signal.interval().equals(ctx.interval())
                ||!signal.candleTime().equals(at)||!signal.evaluatedAt().equals(ctx.evaluatedAt())
                ||!signal.strategyId().matches("STR-[0-9]{3}"))
            throw new IllegalArgumentException("Signal identity mismatch");
    }
    static String sourceDigest(ScanContext ctx,String source,UUID catalogue){
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            Instant previous=null;
            for(var c:ctx.candles()){
                if(c.instrumentId()!=ctx.instrumentId()||!catalogue.equals(c.catalogueVersion())
                        ||!source.equals(c.source())||!ctx.exchange().equals(c.exchange())
                        ||!ctx.tradingSymbol().equals(c.tradingSymbol())||!ctx.interval().equals(c.interval())
                        ||c.fetchedAt()==null||c.fetchedAt().isAfter(ctx.evaluatedAt())
                        ||c.candleTime().plusSeconds(300).isAfter(ctx.evaluatedAt())
                        ||previous!=null&&!previous.plusSeconds(300).equals(c.candleTime()))
                    throw new IllegalArgumentException("Signal source identity mismatch");
                for(String v:new String[]{String.valueOf(c.instrumentId()),catalogue.toString(),c.exchange(),
                    c.tradingSymbol(),c.symbolToken(),c.interval(),c.candleTime().toString(),c.open().stripTrailingZeros().toPlainString(),
                    c.high().stripTrailingZeros().toPlainString(),c.low().stripTrailingZeros().toPlainString(),
                    c.close().stripTrailingZeros().toPlainString(),Long.toString(c.volume()),source,c.fetchedAt().toString()}){
                    byte[] bytes=v.getBytes(StandardCharsets.UTF_8);
                    digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());digest.update(bytes);
                }
                previous=c.candleTime();
            }
            return HexFormat.of().formatHex(digest.digest());
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static OffsetDateTime utc(Instant at){return OffsetDateTime.ofInstant(at,ZoneOffset.UTC);}
}
