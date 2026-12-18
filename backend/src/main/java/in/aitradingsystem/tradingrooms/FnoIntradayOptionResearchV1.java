package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.time.*;
import java.util.ArrayList;
import java.util.List;

/** Experimental same-session signal input. No execution or certification authority. */
final class FnoIntradayOptionResearchV1 {
    static final String SOURCE="UPSTOX_ANALYTICS_INTRADAY_5M";
    static final String CONTRACT="mind.fno-research.intraday-experimental.v1";
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private FnoIntradayOptionResearchV1(){}

    /** Accept a complete previous session only; sparse warm-up bars can invent an EMA cross. */
    static List<FnoLongOptionCrossoverV1.CompletedBar> previousSession(
            List<UpstoxAnalyticsSource.Candle> rows,LocalDate today,Instant observedAt){
        if(rows==null||rows.isEmpty()||today==null||observedAt==null)return List.of();
        LocalDate last=null;
        for(var row:rows){
            if(row==null||row.time()==null||row.close()==null||row.close().signum()<=0)
                return List.of();
            LocalDate day=row.time().atZone(IST).toLocalDate();
            if(!day.isBefore(today))return List.of();
            if(last==null||day.isAfter(last))last=day;
        }
        Instant slot=last.atTime(9,15).atZone(IST).toInstant();
        var out=new ArrayList<FnoLongOptionCrossoverV1.CompletedBar>();
        for(var row:rows){
            if(!row.time().atZone(IST).toLocalDate().equals(last))continue;
            if(!row.time().equals(slot)||slot.plusSeconds(300).isAfter(observedAt))return List.of();
            out.add(new FnoLongOptionCrossoverV1.CompletedBar(slot.plusSeconds(300),observedAt,row.close()));
            slot=slot.plusSeconds(300);
        }
        return out.size()==75 ? List.copyOf(out) : List.of();
    }

    static List<FnoLongOptionCrossoverV1.CompletedBar> completed(
            List<UpstoxAnalyticsSource.Candle> rows,Instant observedAt,Instant asOf){
        if(rows==null||rows.size()>75||observedAt==null||asOf==null||observedAt.isAfter(asOf))
            return List.of();
        var date=asOf.atZone(IST).toLocalDate();
        Instant open=date.atTime(9,15).atZone(IST).toInstant();
        Instant close=date.atTime(15,30).atZone(IST).toInstant();
        if(asOf.isBefore(open)||!asOf.isBefore(close))return List.of();
        long expected=Duration.between(open,observedAt).toSeconds()/300;
        if(expected<1||expected>75)return List.of();
        var out=new ArrayList<FnoLongOptionCrossoverV1.CompletedBar>();
        Instant slot=open;
        for(var row:rows){
            if(row==null||row.time()==null||!row.time().equals(slot)
                    ||row.close()==null||row.close().signum()<=0||!slot.isBefore(close)
                    ||slot.isAfter(observedAt))return List.of();
            Instant end=slot.plusSeconds(300);
            if(end.isAfter(observedAt)) {
                // At most the currently forming final candle; never use its price.
                if(row!=rows.getLast())return List.of();
                break;
            }
            out.add(new FnoLongOptionCrossoverV1.CompletedBar(end,observedAt,row.close()));
            slot=end;
        }
        if(out.size()!=expected||out.isEmpty()||!freshClose(out.getLast().exchangeCloseAt(),asOf))
            return List.of();
        return List.copyOf(out);
    }

    static boolean freshClose(Instant closed,Instant now){
        return closed!=null&&now!=null&&!closed.isAfter(now)
            &&Duration.between(closed,now).compareTo(Duration.ofMinutes(5))<0
            &&closed.atZone(IST).toLocalDate().equals(now.atZone(IST).toLocalDate());
    }
}
