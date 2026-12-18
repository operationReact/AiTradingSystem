package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import in.aitradingsystem.provider.upstox.UpstoxApiClient.MarginInstrument;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Broker margin estimate only; no broker orders, funds read, or assumed maximum loss. */
@Service
class MindOptionMarginService {
    record Estimate(long requiredPaise,long reservePaise,Instant fetchedAt) {}
    private final CustomerUpstoxOAuthService upstox;
    private final Clock clock;
    private final boolean enabled;
    MindOptionMarginService(CustomerUpstoxOAuthService upstox,Clock clock,
        @Value("${app.mind.fno-margin-paper.enabled:false}") boolean enabled){
        this.upstox=upstox;this.clock=clock;this.enabled=enabled;
    }
    boolean enabled(){return enabled;}
    Optional<Estimate> estimate(UUID owner,String focus,List<FnoBasketPayoff.Leg> legs){
        if(!enabled)return Optional.empty();
        try {
            FnoBasketPayoff.validate(legs);
            String product="SWING".equals(focus)?"D":"I";
            var request=legs.stream().map(l->new MarginInstrument(l.key(),Math.abs(l.quantity()),product,
                l.quantity()>0?"BUY":"SELL",l.quantity()>0?l.ask():l.bid())).toList();
            var reply=upstox.optionBasketMargin(owner,request);
            if(reply==null||!"UPSTOX".equals(reply.provider())||reply.fetchedAt()==null
                ||reply.fetchedAt().isAfter(clock.instant())||reply.fetchedAt().isBefore(clock.instant().minusSeconds(30))
                ||reply.data()==null||!reply.data().isObject())return Optional.empty();
            var required=reply.data().get("required_margin");
            var finalMargin=reply.data().get("final_margin");
            if(required==null||!required.isNumber()||required.decimalValue().signum()<=0)return Optional.empty();
            BigDecimal amount=required.decimalValue();
            if(finalMargin!=null&&finalMargin.isNumber()&&finalMargin.decimalValue().signum()>0)
                amount=amount.max(finalMargin.decimalValue());
            // Conservative virtual allocation, not an exchange SPAN replication.
            long requiredPaise=amount.movePointRight(2).setScale(0,RoundingMode.CEILING).longValueExact();
            long buffer=BigDecimal.valueOf(requiredPaise).multiply(new BigDecimal("1.25"))
                .setScale(0,RoundingMode.CEILING).longValueExact();
            var entry=FnoBasketPayoff.cash(legs,false);
            long reserve=Math.addExact(buffer,Math.addExact(Math.max(0,Math.negateExact(entry.net())),entry.fees()));
            return Optional.of(new Estimate(requiredPaise,reserve,reply.fetchedAt()));
        }catch(RuntimeException unavailable){return Optional.empty();}
    }
}
