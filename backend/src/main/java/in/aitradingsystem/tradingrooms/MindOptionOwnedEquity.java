package in.aitradingsystem.tradingrooms;

import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Exact paper shares in manually managed delivery rooms only. Never reads LIVE holdings or creates cash equity orders. */
@Component
public final class MindOptionOwnedEquity {
    private final JdbcClient jdbc;
    private final UpstoxNseEquityIsinSource isin;
    private final MarketLastTickStore ticks;
    MindOptionOwnedEquity(JdbcClient jdbc,UpstoxNseEquityIsinSource isin,MarketLastTickStore ticks){
        this.jdbc=jdbc;this.isin=isin;this.ticks=ticks;
    }
    record Holding(UUID room,long instrument,String symbol,int shares){}
    record Coverage(Holding holding,int shares,BigDecimal mark,Instant markedAt){}
    public record Overlay(int reservedShares,BigDecimal entryEquityMark,BigDecimal currentEquityMark,Long combinedPnlPaise){}
    private static final String HELD="""
        SELECT p.room_id,p.instrument_id,i.trading_symbol,p.quantity
        FROM customer_paper_manual_position p JOIN customer_trading_room r ON r.id=p.room_id AND r.user_id=p.user_id
        JOIN instrument_master i ON i.instrument_id=p.instrument_id AND i.active AND i.exchange='NSE'
        WHERE p.user_id=:owner AND r.mode='PAPER' AND r.status='PAPER_FUNDED' AND r.market_scope='EQUITY'
          AND r.focus IN ('SWING','LONG_TERM') AND r.name NOT LIKE 'Mind Auto%' AND p.quantity>0
          AND EXISTS (SELECT 1 FROM customer_paper_manual_order o WHERE o.room_id=p.room_id AND o.user_id=p.user_id
            AND o.instrument_id=p.instrument_id AND o.side='BUY')
        ORDER BY p.room_id,p.instrument_id
        """;
    private List<Holding> holdings(UUID owner){
        return jdbc.sql(HELD+" LIMIT 200").param("owner",owner)
            .query((rs,i)->new Holding(rs.getObject(1,UUID.class),rs.getLong(2),rs.getString(3),rs.getInt(4))).list();
    }
    private String key(Holding h){return isin.resolve("NSE",h.symbol()).map(x->"NSE_EQ|"+x).orElse("");}
    List<String> underlyings(UUID owner){
        if(owner==null)return List.of();
        return holdings(owner).stream().map(this::key).filter(k->!k.isEmpty()).distinct().limit(4).toList();
    }
    private MarketLastTickStore.LastTick mark(long instrument,Instant at){
        var tick=ticks.lastFor(List.of(instrument)).get(instrument);
        return tick==null||tick.ltp()==null||tick.ltp().signum()<=0||tick.exchangeAt()==null
            ||tick.exchangeAt().isAfter(at)||tick.exchangeAt().isBefore(at.minusSeconds(15))?null:tick;
    }
    /** Position row is locked before checking open reservations. No equity wallet lock is acquired from the option wallet transaction. */
    Coverage lockCoverage(UUID owner,String underlying,int shares,Instant now){
        if(owner==null||underlying==null||!underlying.startsWith("NSE_EQ|")||shares<=0)return null;
        for(var h:holdings(owner)){
            if(h.shares()<shares||!underlying.equals(key(h)))continue;
            var locked=jdbc.sql("""
                SELECT quantity FROM customer_paper_manual_position WHERE room_id=:room AND user_id=:owner
                  AND instrument_id=:instrument FOR UPDATE
                """).param("room",h.room()).param("owner",owner).param("instrument",h.instrument()).query(Integer.class).optional();
            if(locked.isEmpty())continue;
            long reserved=jdbc.sql("""
                SELECT COALESCE(SUM(shares),0)::bigint FROM mind_option_equity_reservation
                WHERE equity_room_id=:room AND instrument_id=:instrument AND released_at IS NULL
                """).param("room",h.room()).param("instrument",h.instrument()).query(Long.class).single();
            if(locked.get()-reserved<shares)continue;
            var q=mark(h.instrument(),now);
            if(q!=null&&underlying.equals(key(h)))return new Coverage(h,shares,q.ltp(),q.exchangeAt());
        }
        return null;
    }
    void reserve(UUID basket,UUID owner,String underlying,Coverage c,Instant now){
        var h=c.holding();
        jdbc.sql("""
            INSERT INTO mind_option_equity_reservation(basket_id,user_id,equity_room_id,instrument_id,underlying_key,shares,entry_equity_mark,entry_mark_at,reserved_at)
            VALUES(:basket,:owner,:room,:instrument,:key,:shares,:mark,:markAt,:now)
            """).param("basket",basket).param("owner",owner).param("room",h.room()).param("instrument",h.instrument())
            .param("key",underlying).param("shares",c.shares()).param("mark",c.mark()).param("markAt",java.sql.Timestamp.from(c.markedAt()))
            .param("now",java.sql.Timestamp.from(now)).update();
    }
    private record Reservation(long instrument,int shares,BigDecimal entry){}
    private Reservation read(UUID basket,UUID owner){
        return jdbc.sql("""
            SELECT instrument_id,shares,entry_equity_mark FROM mind_option_equity_reservation
            WHERE basket_id=:basket AND user_id=:owner AND released_at IS NULL
            """).param("basket",basket).param("owner",owner)
            .query((rs,i)->new Reservation(rs.getLong(1),rs.getInt(2),rs.getBigDecimal(3))).optional().orElse(null);
    }
    Overlay overlay(UUID basket,UUID owner,Instant now,Long optionPnl){
        var r=read(basket,owner);if(r==null)return null;
        var q=mark(r.instrument(),now);
        return new Overlay(r.shares(),r.entry(),q==null?null:q.ltp(),
            q==null||optionPnl==null?null:combined(r.entry(),q.ltp(),r.shares(),optionPnl));
    }
    void release(UUID basket,UUID owner,Instant now,long optionPnl){
        var r=read(basket,owner);if(r==null)throw new IllegalStateException("OWNED_EQUITY_RESERVATION_MISSING");
        var q=mark(r.instrument(),now);
        if(jdbc.sql("""
            UPDATE mind_option_equity_reservation SET released_at=:at,exit_equity_mark=:mark,exit_mark_at=:markAt,combined_pnl_paise=:combined
            WHERE basket_id=:basket AND user_id=:owner AND released_at IS NULL
            """).param("at",java.sql.Timestamp.from(now)).param("mark",q==null?null:q.ltp(),java.sql.Types.NUMERIC)
            .param("markAt",q==null?null:java.sql.Timestamp.from(q.exchangeAt()),java.sql.Types.TIMESTAMP)
            .param("combined",q==null?null:combined(r.entry(),q.ltp(),r.shares(),optionPnl),java.sql.Types.BIGINT)
            .param("basket",basket).param("owner",owner).update()!=1)throw new IllegalStateException("OWNED_EQUITY_RELEASE_FAILED");
    }
    static long combined(BigDecimal entry,BigDecimal exit,int shares,long optionPnl){
        return Math.addExact(optionPnl,FnoBasketPayoff.paise(exit.subtract(entry).multiply(BigDecimal.valueOf(shares))));
    }
    static boolean eligible(String strategy,boolean stock,boolean positional,String regime){
        if(!stock||!positional)return false;
        return switch(strategy){
            case "strategy.STR-187","strategy.STR-189" -> Set.of("TREND_DOWN","EXPANSION").contains(regime);
            case "strategy.STR-188" -> "RANGE".equals(regime);
            default -> false;
        };
    }
    static boolean shape(String strategy,List<FnoBasketPlan.Part> parts,BigDecimal spot){
        if(parts==null||spot==null||parts.stream().anyMatch(p->p.leg()==null))return false;
        long puts=parts.stream().filter(p->p.lots()==1&&"PE".equals(p.leg().side())&&p.strike().compareTo(spot)<0).count();
        long calls=parts.stream().filter(p->p.lots()==-1&&"CE".equals(p.leg().side())&&p.strike().compareTo(spot)>0).count();
        return switch(strategy){
            case "strategy.STR-187" -> parts.size()==1&&puts==1;
            case "strategy.STR-188" -> parts.size()==1&&calls==1;
            case "strategy.STR-189" -> parts.size()==2&&puts==1&&calls==1;
            default -> false;
        };
    }
    /** Option cash stress only (not a maximum); stock appreciation stays in the equity room. */
    static long shortCallStress(List<FnoBasketPayoff.Leg> legs,BigDecimal spot,int shares){
        FnoBasketPayoff.validate(legs);
        if(spot==null||spot.signum()<=0||shares<=0||
            legs.stream().filter(l->"CE".equals(l.type())).mapToLong(FnoBasketPayoff.Leg::quantity).sum()!=-(long)shares)
            throw new IllegalArgumentException("COVERED_CALL_QUANTITY_MISMATCH");
        var stressed=spot.multiply(new BigDecimal("1.20"));
        var settlement=FnoBasketPayoff.settle(legs.stream().map(l->new FnoBasketPayoff.SettlementLeg(l.type(),l.strike(),l.quantity())).toList(),stressed);
        var entry=FnoBasketPayoff.cash(legs,false);
        return Math.max(1,Math.addExact(Math.max(0,Math.negateExact(Math.addExact(entry.net(),settlement.net()))),entry.fees()));
    }
}
