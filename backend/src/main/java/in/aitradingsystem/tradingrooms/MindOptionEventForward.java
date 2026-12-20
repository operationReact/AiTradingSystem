package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Separate prospective PAPER hypothesis: no retrospective result or post-event quote can authorize entry. */
final class MindOptionEventForward {
    static final String ID="strategy.STR-202";
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private MindOptionEventForward(){}
    static boolean highIv(FnoIvRankResearchService.IvContext c,Instant now){
        return c!=null&&c.sessions()>=200&&c.asOf()!=null&&!c.asOf().isAfter(now)
            &&!c.asOf().isBefore(now.minusSeconds(180))&&c.currentIv()!=null&&c.currentIv().signum()>0
            &&c.rank()!=null&&c.rank().compareTo(BigDecimal.valueOf(70))>=0&&c.rank().compareTo(BigDecimal.valueOf(100))<=0;
    }
    static MindOptionEventGate.Event select(String underlying,boolean intraday,LocalDate expiry,Instant now,
            FnoIvRankResearchService.IvContext context,List<MindOptionEventGate.Event> events,MarketSessionCalendar calendar){
        if(intraday||!FnoLongOptionCrossoverV1.UNDERLYING.equals(underlying)||!highIv(context,now)||expiry==null||events==null)return null;
        var today=now.atZone(IST).toLocalDate();
        var relevant=events.stream().filter(e->e!=null&&(e.underlyingKey()==null||underlying.equals(e.underlyingKey()))
            &&e.eventDate()!=null&&!e.eventDate().isBefore(today)&&!e.eventDate().isAfter(expiry)).toList();
        // A second known risk event is not silently ignored.
        if(relevant.size()!=1)return null;
        var e=relevant.getFirst();
        if(e.id()==null||e.startsAt()==null||!Set.of("RBI_POLICY","UNION_BUDGET").contains(e.kind())
            ||!e.startsAt().isAfter(now.plusSeconds(3600))||e.startsAt().isAfter(now.plus(Duration.ofHours(72)))
            ||!e.startsAt().atZone(IST).toLocalDate().equals(e.eventDate())
            ||!calendar.isInsideFnoSession(e.startsAt()))return null;
        // Operator-attested schedule with restricted official source domains, not a claim of automatic source verification.
        try{
            var uri=java.net.URI.create(e.sourceUrl());
            if(!"https".equals(uri.getScheme())||uri.getUserInfo()!=null||uri.getHost()==null||
                !Set.of("rbi.org.in","www.rbi.org.in","www.indiabudget.gov.in","indiabudget.gov.in","www.pib.gov.in","pib.gov.in").contains(uri.getHost().toLowerCase(Locale.ROOT)))return null;
        }catch(RuntimeException invalid){return null;}
        LocalDate following=e.eventDate().plusDays(1);
        while(!calendar.isTradingDay(following)&&following.isBefore(expiry))following=following.plusDays(1);
        return following.isBefore(expiry)?e:null;
    }
    static String attach(String plan,MindOptionEventGate.Event e,FnoIvRankResearchService.IvContext c){
        var json=(ObjectNode)MindOptionForwardPlan.parse(plan);
        json.put("eventId",e.id().toString());json.put("eventStartsAt",e.startsAt().toString());
        json.put("eventDate",e.eventDate().toString());json.put("eventSourceUrl",e.sourceUrl());
        json.put("preEventIvRank",c.rank());json.put("preEventIv",c.currentIv());json.put("preEventIvAsOf",c.asOf().toString());
        return json.toString();
    }
    static boolean same(JsonNode plan,MindOptionEventGate.Event e){
        return plan!=null&&e!=null&&e.id().toString().equals(plan.path("eventId").asText())
            &&e.startsAt().toString().equals(plan.path("eventStartsAt").asText())
            &&e.eventDate().toString().equals(plan.path("eventDate").asText())
            &&e.sourceUrl().equals(plan.path("eventSourceUrl").asText());
    }
    static boolean shape(List<FnoBasketPlan.Part> parts,BigDecimal anchor){
        if(parts==null||parts.size()!=4||anchor==null)return false;
        var sorted=parts.stream().sorted(Comparator.comparing(FnoBasketPlan.Part::strike)).toList();
        return sorted.stream().allMatch(p->p.leg()!=null)
            &&sorted.get(0).lots()==1&&"PE".equals(sorted.get(0).leg().side())
            &&sorted.get(1).lots()==-1&&"PE".equals(sorted.get(1).leg().side())
            &&sorted.get(2).lots()==-1&&"CE".equals(sorted.get(2).leg().side())
            &&sorted.get(3).lots()==1&&"CE".equals(sorted.get(3).leg().side())
            &&sorted.get(0).strike().compareTo(sorted.get(1).strike())<0
            &&sorted.get(1).strike().compareTo(anchor)<0&&sorted.get(2).strike().compareTo(anchor)>0
            &&sorted.get(2).strike().compareTo(sorted.get(3).strike())<0;
    }
    static boolean alreadyTraded(JdbcClient jdbc,UUID room,UUID event){
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM mind_option_event_trade WHERE room_id=:room AND event_id=:event)")
            .param("room",room).param("event",event).query(Boolean.class).single();
    }
    static void record(JdbcClient jdbc,UUID basket,UUID room,MindOptionEventGate.Event e,FnoIvRankResearchService.IvContext c){
        jdbc.sql("""
            INSERT INTO mind_option_event_trade(basket_id,room_id,event_id,event_date,event_starts_at,source_url,entry_iv_rank,entry_iv,entry_iv_at)
            VALUES(:basket,:room,:event,:date,:starts,:url,:rank,:iv,:ivAt)
            """).param("basket",basket).param("room",room).param("event",e.id()).param("date",e.eventDate())
            .param("starts",java.sql.Timestamp.from(e.startsAt())).param("url",e.sourceUrl()).param("rank",c.rank())
            .param("iv",c.currentIv()).param("ivAt",java.sql.Timestamp.from(c.asOf())).update();
    }
    static boolean exitDue(JdbcClient jdbc,UUID basket,Instant now){
        // Exit on the first fresh market quote of the following trading day (not at the unverified event end).
        // A changed/cancelled schedule is also an independent exit condition.
        return jdbc.sql("""
            SELECT t.event_date<:today OR e.id IS NULL OR e.starts_at IS DISTINCT FROM t.event_starts_at
                OR e.event_date IS DISTINCT FROM t.event_date OR e.source_url IS DISTINCT FROM t.source_url
            FROM mind_option_event_trade t LEFT JOIN mind_option_event e ON e.id=t.event_id WHERE t.basket_id=:basket
            """).param("today",now.atZone(IST).toLocalDate()).param("basket",basket).query(Boolean.class).optional().orElse(true);
    }
}
