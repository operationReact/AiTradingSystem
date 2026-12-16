package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.angelone.AppAngelOneMarketFeedService;
import in.aitradingsystem.provider.angelone.CustomerAngelOneLiveQuoteService.LiveQuote;
import in.aitradingsystem.user.CustomerIdentityStore;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Disabled-by-default private SSE pilot. The public account proxy/filter are
 * deliberately NOT extended. This is display-only, not an execution quote or
 * a complete trade feed. One subscriber, one worker, 30 NSE cash equities,
 * latest-state coalescing, short-lived stream; no broker subscriptions or DB writes.
 */
@RestController
@RequestMapping("/api/customer/market-data/owner-stream-pilot")
@ConditionalOnProperty(name="minttick.owner-quote-stream-pilot.enabled",havingValue="true")
public final class OwnerMarketQuoteStreamPilot implements AutoCloseable {
    private static final int MAX_ROWS=30;
    private final AppAngelOneMarketFeedService feed;
    private final InstrumentMasterService instruments;
    private final CustomerIdentityStore identities;
    private final GoldenSourceRightsRepository rights;
    private final Clock clock;
    private final String ownerSubject;
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor(task->{
        var thread=new Thread(task,"owner-quote-stream-pilot");
        thread.setDaemon(true);return thread;
    });
    private Subscriber subscriber;
    private boolean closed;

    public record Snapshot(Instant generatedAt,List<LiveQuote> rows) {
        public Snapshot { rows=List.copyOf(rows); }
    }
    private static final class Subscriber {
        final JwtAuthenticationToken auth;
        final List<Long> ids;
        final SseEmitter emitter;
        final Instant until;
        List<LiveQuote> previous;
        Instant lastSent;
        Subscriber(JwtAuthenticationToken auth,List<Long> ids,SseEmitter emitter,Instant until){
            this.auth=auth;this.ids=ids;this.emitter=emitter;this.until=until;
        }
    }

    public OwnerMarketQuoteStreamPilot(AppAngelOneMarketFeedService feed,InstrumentMasterService instruments,
            CustomerIdentityStore identities,GoldenSourceRightsRepository rights,Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject){
        this.feed=feed;this.instruments=instruments;this.identities=identities;this.rights=rights;this.clock=clock;
        this.ownerSubject=ownerSubject==null?"":ownerSubject.trim();
        worker.scheduleWithFixedDelay(this::publish,0,500,TimeUnit.MILLISECONDS);
    }

    private boolean authorized(Authentication auth,Instant now){
        if(!(auth instanceof JwtAuthenticationToken jwt)||ownerSubject.isBlank()
                ||!ownerSubject.equals(jwt.getToken().getSubject())||jwt.getToken().getIssuer()==null
                ||jwt.getToken().getExpiresAt()==null||!jwt.getToken().getExpiresAt().isAfter(now)
                ||jwt.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))
            return false;
        return identities.find("cognito",jwt.getToken().getIssuer().toString(),ownerSubject)
                .filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role())).isPresent()
            && rights.isPermitted("ANGEL_ONE","live_equity",GoldenSourceRightsRepository.Use.END_USER_DISPLAY,now);
    }

    private List<Instrument> resolve(List<Long> ids){
        var active=instruments.activeInstrumentsByIds(ids);
        return ids.stream().map(id->{
            var instrument=active.get(id);
            if(instrument==null||instrument.id()!=id||!"NSE".equals(instrument.exchange())
                    ||!"NSE_CM".equals(instrument.exchangeSegment())
                    ||!"EQ".equalsIgnoreCase(instrument.instrumentType())
                    ||!instrument.tradingSymbol().endsWith("-EQ"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"NSE cash equities only");
            return instrument;
        }).toList();
    }

    @GetMapping(produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public synchronized ResponseEntity<SseEmitter> stream(Authentication auth,@RequestParam List<Long> instrumentIds){
        Instant now=clock.instant();
        if(!authorized(auth,now))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner display access required");
        if(instrumentIds==null||instrumentIds.isEmpty()||instrumentIds.size()>MAX_ROWS
                ||instrumentIds.stream().anyMatch(id->id==null||id<1)
                ||instrumentIds.stream().distinct().count()!=instrumentIds.size())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid pilot roster");
        if(closed||subscriber!=null)throw new ResponseStatusException(HttpStatus.CONFLICT,"Pilot stream unavailable");
        var ids=List.copyOf(instrumentIds);
        resolve(ids);
        var emitter=new SseEmitter(60000L);
        var sub=new Subscriber((JwtAuthenticationToken)auth,ids,emitter,now.plusSeconds(60));
        subscriber=sub;
        emitter.onCompletion(()->remove(sub));
        emitter.onTimeout(()->remove(sub));
        emitter.onError(error->remove(sub));
        return ResponseEntity.ok().header("X-Accel-Buffering","no").cacheControl(CacheControl.noStore()).body(emitter);
    }

    private synchronized void remove(Subscriber sub){
        if(subscriber==sub)subscriber=null;
    }
    private void finish(Subscriber sub){
        // Retain the single slot until the old emitter is completed.
        try{sub.emitter.complete();}finally{remove(sub);}
    }
    private synchronized Subscriber current(){return subscriber;}
    static boolean shouldSend(List<LiveQuote> previous,List<LiveQuote> next,Instant lastSent,Instant now){
        return previous==null||!previous.equals(next)||lastSent==null||!now.isBefore(lastSent.plusSeconds(5));
    }

    private void publish(){
        Subscriber sub=current();
        if(sub==null)return;
        try{
            Instant now=clock.instant();
            if(!now.isBefore(sub.until)||!authorized(sub.auth,now)){finish(sub);return;}
            // Re-resolve active catalogue identity so a replaced listing cannot
            // continue to deliver stale instrument mappings.
            var rows=List.copyOf(feed.cachedSnapshot(resolve(sub.ids)));
            if(rows.size()!=sub.ids.size()){finish(sub);return;}
            for(int i=0;i<rows.size();i++)
                if(rows.get(i).instrumentId()!=sub.ids.get(i)){finish(sub);return;}
            now=clock.instant();
            if(current()!=sub)return;
            if(!now.isBefore(sub.until)||!authorized(sub.auth,now)){finish(sub);return;}
            if(shouldSend(sub.previous,rows,sub.lastSent,now)){
                sub.emitter.send(SseEmitter.event().name("snapshot").data(new Snapshot(now,rows)));
                sub.previous=rows;sub.lastSent=now;
            }
        }catch(Exception unavailable){finish(sub);}
    }

    @PreDestroy @Override public void close(){
        Subscriber sub;
        synchronized(this){closed=true;sub=subscriber;}
        worker.shutdownNow();
        if(sub!=null)finish(sub);
    }
}
