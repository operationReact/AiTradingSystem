package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Atomic real-quote virtual baskets. No broker dependency or uncovered call exposure. */
@Service
@ConditionalOnProperty(name={"minttick.upstox-fno.paper-enabled","minttick.upstox-fno.v3-feed-enabled"},havingValue="true")
public class MindOptionBasketService {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private final JdbcClient jdbc;
    private final CustomerFnoDiscoveryController discovery;
    private final UpstoxFnoV3LiveFeedService feed;
    private final MarketSessionCalendar calendar;
    private final CustomerMindFnoResearchController research;
    private final Clock clock;
    private final boolean enabled;
    record Wallet(long initial,long cash,boolean halted,String focus) {}
    record Basket(UUID id,String strategy,LocalDate expiry,long locked,long entryNet) {}
    record Holding(String key,String type,BigDecimal strike,int quantity) {}
    record Quoted(FnoBasketPayoff.Leg leg,Instant exchange,Instant observed) {}
    record Signal(String strategy,Instant bar,BigDecimal anchor) {}

    public MindOptionBasketService(JdbcClient jdbc,CustomerFnoDiscoveryController discovery,
            UpstoxFnoV3LiveFeedService feed,MarketSessionCalendar calendar,
            CustomerMindFnoResearchController research,Clock clock,
            @Value("${app.mind.fno-basket-paper.enabled:false}") boolean enabled) {
        this.jdbc=jdbc;this.discovery=discovery;this.feed=feed;this.calendar=calendar;
        this.research=research;this.clock=clock;this.enabled=enabled;
    }
    boolean handles(UUID owner,UUID room) {
        return enabled || hasOpen(owner,room);
    }
    boolean hasOpen(UUID owner,UUID room) {
        return jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner AND closed_at IS NULL)
            """).param("room",room).param("owner",owner).query(Boolean.class).single();
    }
    @Transactional
    public CustomerMindFnoPaperCycleService.CycleResult run(UUID owner,UUID room,Instant lease) {
        Instant now=clock.instant();
        var wallet=jdbc.sql("""
            SELECT a.initial_cash_paise,a.available_cash_paise,a.halted,r.focus
            FROM customer_paper_account a JOIN customer_trading_room r ON r.id=a.room_id AND r.user_id=a.user_id
            WHERE a.room_id=:room AND a.user_id=:owner AND r.mode='PAPER' AND r.status='PAPER_FUNDED'
              AND r.market_scope='FNO' AND r.focus IN ('INTRADAY','SWING')
            FOR UPDATE OF a
            """).param("room",room).param("owner",owner).query((rs,i)->new Wallet(rs.getLong(1),rs.getLong(2),rs.getBoolean(3),rs.getString(4))).optional();
        if(wallet.isEmpty()||lease==null)return result(now,room,"BLOCKED","BASKET_ROOM_OR_LEASE_REQUIRED",null,null,null,null);
        boolean authorized=jdbc.sql("""
            SELECT enabled FROM mind_fno_paper_automation WHERE room_id=:room AND user_id=:owner
            AND enabled=TRUE AND lease_until=:lease AND lease_until>clock_timestamp() FOR UPDATE
            """).param("room",room).param("owner",owner).param("lease",java.sql.Timestamp.from(lease)).query(Boolean.class).optional().orElse(false);
        if(!authorized)return result(now,room,"BLOCKED","BASKET_LEASE_OR_SESSION_INVALID",null,null,null,null);
        var open=jdbc.sql("""
            SELECT id,strategy_id,expiry,locked_paise,entry_flow_paise-entry_fees_paise
            FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner AND closed_at IS NULL
            ORDER BY expiry,created_at,id FOR UPDATE
            """).param("room",room).param("owner",owner).query((rs,i)->new Basket(rs.getObject(1,UUID.class),rs.getString(2),rs.getObject(3,LocalDate.class),rs.getLong(4),rs.getLong(5))).list();
        CustomerMindFnoPaperCycleService.CycleResult hold=null,unhealthy=null;
        long locked=0;
        // Defensive exits always precede entries; a bad quote on one strategy must
        // not prevent another from closing. One ledger mutation per leased cycle.
        for(var b:open){
            locked=Math.addExact(locked,b.locked());
            var outcome=closeIfNeeded(owner,room,wallet.get(),b,now,lease);
            if(!"NONE".equals(outcome.action()))return outcome;
            if("BASKET_TARGET_STOP_NOT_REACHED".equals(outcome.reasonCode()))hold=outcome;
            else unhealthy=outcome;
        }
        if(unhealthy!=null)return unhealthy;
        if(!calendar.isInsideFnoSession(now))return result(now,room,"NO_TRADE","BASKET_SESSION_CLOSED",null,null,null,null);
        if(!enabled||wallet.get().halted())return result(now,room,"NO_TRADE","BASKET_ENTRY_DISABLED_OR_PAUSED",null,null,null,null);
        if(!now.atZone(IST).toLocalTime().isBefore(LocalTime.of(14,55)))return result(now,room,"NO_TRADE","BASKET_ENTRY_CUTOFF",null,null,null,null);
        boolean single=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM customer_paper_fno_position WHERE room_id=:room AND user_id=:owner AND quantity>0)
            """).param("room",room).param("owner",owner).query(Boolean.class).single();
        if(single)return result(now,room,"HOLD","SINGLE_OPTION_POSITION_EXISTS",null,null,null,null);
        var candidates=signals(now);
        if(candidates.isEmpty())return hold!=null?hold:result(now,room,"NO_TRADE","BASKET_NO_VERIFIED_REGIME_SIGNAL",null,null,null,null);
        Set<String> unavailable=new HashSet<>();
        open.forEach(b->unavailable.add(b.strategy()));
        unavailable.addAll(jdbc.sql("""
            SELECT strategy_id FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner AND signal_at=:bar
            """).param("room",room).param("owner",owner).param("bar",java.sql.Timestamp.from(candidates.getFirst().bar())).query(String.class).list());
        var signal=nextCandidate(candidates,unavailable,clock.instant());
        if(signal==null)return hold!=null?hold:result(now,room,"NO_TRADE","BASKET_SIGNAL_ALREADY_TRADED",null,null,null,null);
        LocalDate today=now.atZone(IST).toLocalDate();
        var listing=discovery.internalExpiries();
        if(listing==null||!"VERIFIED".equals(listing.status())||listing.expiries()==null)
            return result(now,room,"BLOCKED","BASKET_EXPIRIES_UNAVAILABLE",signal.strategy(),null,null,null);
        var expiry=listing.expiries().stream().filter(Objects::nonNull)
            .filter(d->!d.isBefore(today.plusDays("SWING".equals(wallet.get().focus())?3:0))&&!d.isAfter(today.plusDays(45))).min(LocalDate::compareTo);
        if(expiry.isEmpty())return result(now,room,"BLOCKED","BASKET_EXPIRY_UNAVAILABLE",signal.strategy(),null,null,null);
        var market=discovery.internalPaperMarket(expiry.get());
        if(market==null||!FnoLongOptionCrossoverV1.UNDERLYING.equals(market.underlyingKey())||!expiry.get().equals(market.expiry())
                ||!market.displayRightsVerified()||!"FRESH_QUOTES".equals(market.status()))
            return result(now,room,"BLOCKED","BASKET_MARKET_UNAVAILABLE",signal.strategy(),null,null,null);
        var parts=FnoBasketPlan.select(signal.strategy(),market.strikes(),signal.anchor());
        if(parts.isEmpty())return result(now,room,"NO_TRADE","BASKET_STRIKES_UNAVAILABLE",signal.strategy(),null,null,null);
        List<Quoted> quoted=new ArrayList<>();
        int lot=parts.getFirst().leg()==null?0:parts.getFirst().leg().lotSize();
        if(lot<=0||lot>10000)return result(now,room,"BLOCKED","BASKET_LOT_INVALID",signal.strategy(),null,null,null);
        for(var p:parts){
            var leg=p.leg();
            if(leg==null||leg.lotSize()!=lot||!leg.quoteFresh()||!leg.paperEligible())
                return result(now,room,"BLOCKED","BASKET_LEG_NOT_ELIGIBLE",signal.strategy(),null,null,null);
            var q=quote(new Holding(leg.instrumentKey(),leg.side(),p.strike(),p.lots()*lot),true);
            if(q==null)return result(now,room,"BLOCKED","BASKET_LEG_QUOTE_UNAVAILABLE",signal.strategy(),null,null,null);
            quoted.add(q);
        }
        if(!coherent(quoted,clock.instant())||!FnoIntradayOptionResearchV1.freshClose(signal.bar(),clock.instant()))
            return result(now,room,"BLOCKED","BASKET_QUOTES_OR_SIGNAL_STALE",signal.strategy(),null,null,null);
        var legs=quoted.stream().map(Quoted::leg).toList();
        long risk; FnoBasketPayoff.Cash entry;
        try {risk=FnoBasketPayoff.maxLoss(legs);entry=FnoBasketPayoff.cash(legs,false);}
        catch(IllegalArgumentException|ArithmeticException invalid){return result(now,room,"BLOCKED","BASKET_RISK_INVALID",signal.strategy(),null,null,null);}
        // Do not trade an uneconomic debit/credit structure with the wrong cash-flow sign.
        boolean credit=List.of("strategy.STR-185","strategy.STR-186","strategy.STR-196","strategy.STR-197").contains(signal.strategy());
        if(credit&&entry.net()<=0||!credit&&entry.net()>=0&& !signal.strategy().startsWith("experimental."))
            return result(now,room,"NO_TRADE","BASKET_NET_PREMIUM_INVALID",signal.strategy(),null,null,null);
        if(risk>riskBudget(wallet.get(),locked))return result(now,room,"NO_TRADE","BASKET_RISK_BUDGET_EXCEEDED",signal.strategy(),null,null,null);
        UUID id=UUID.randomUUID();
        if(!leaseValid(owner,room,lease))return result(now,room,"BLOCKED","BASKET_LEASE_EXPIRED",signal.strategy(),null,null,null);
        int inserted=jdbc.sql("""
            INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,locked_paise,entry_flow_paise,entry_fees_paise,created_at)
            VALUES(:id,:room,:owner,:strategy,:signal,:expiry,:locked,:flow,:fees,:at)
            ON CONFLICT (room_id,strategy_id,signal_at) DO NOTHING
            """).param("id",id).param("room",room).param("owner",owner).param("strategy",signal.strategy()).param("signal",java.sql.Timestamp.from(signal.bar()))
            .param("expiry",expiry.get()).param("locked",risk).param("flow",entry.flow()).param("fees",entry.fees()).param("at",java.sql.Timestamp.from(now)).update();
        if(inserted==0)return result(now,room,"NO_TRADE","BASKET_SIGNAL_ALREADY_TRADED",signal.strategy(),null,null,null);
        for(var q:quoted){var l=q.leg();jdbc.sql("""
            INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,signed_quantity,entry_price,entry_exchange_at,entry_observed_at)
            VALUES(:id,:key,:type,:strike,:qty,:price,:exchange,:observed)
            """).param("id",id).param("key",l.key()).param("type",l.type()).param("strike",l.strike()).param("qty",l.quantity())
            .param("price",l.quantity()>0?l.ask():l.bid()).param("exchange",java.sql.Timestamp.from(q.exchange())).param("observed",java.sql.Timestamp.from(q.observed())).update();}
        long cash=wallet.get().cash()-risk;updateWallet(owner,room,cash,0);
        return result(now,room,"FILLED_PENDING_AUDIT","BASKET_ATOMIC_ENTRY","ENTER",signal.strategy(),id,0L,cash);
    }
    static long riskBudget(Wallet wallet,long locked){
        // Keep at least half initial capital outside estimated expiry-risk locks;
        // individual structures retain the existing 10% initial-capital cap.
        return Math.max(0,Math.min(Math.min(wallet.initial()/10,wallet.cash()),wallet.initial()/2-locked));
    }
    static Signal nextCandidate(List<Signal> candidates,Set<String> unavailable,Instant now){
        if(candidates.isEmpty())return null;
        // Rotate through eligible structures on every 20-second slot, not once a day.
        // Already open or previously entered for this signal are skipped.
        int start=Math.floorMod(Math.floorDiv(now.getEpochSecond(),20),candidates.size());
        for(int offset=0;offset<candidates.size();offset++){
            var signal=candidates.get((start+offset)%candidates.size());
            if(!unavailable.contains(signal.strategy()))return signal;
        }
        return null;
    }
    private List<Signal> signals(Instant now){
        var d=research.inspectForOwnedPaperWorker();
        if(d!=null&&"RESEARCH_CANDIDATE".equals(d.status())&&FnoIntradayOptionResearchV1.CONTRACT.equals(d.contractVersion())
                &&FnoIntradayOptionResearchV1.freshClose(d.latestCompletedCloseAt(),clock.instant())&&d.strike()!=null&&d.signal()!=null){
            List<String> strategies=switch(d.signal()){
                case "BUY_CALL_RESEARCH" -> List.of("strategy.STR-183","strategy.STR-185","experimental.CALL_BACKSPREAD","strategy.STR-181");
                case "BUY_PUT_RESEARCH" -> List.of("strategy.STR-184","strategy.STR-186","experimental.PUT_BACKSPREAD","strategy.STR-182");
                default -> List.of();
            };
            return strategies.stream().map(id->new Signal(id,d.latestCompletedCloseAt(),d.strike())).toList();
        }
        if(d==null||!"NO_TRADE".equals(d.status())||!"NO_NEW_DIRECTIONAL_CROSSOVER".equals(d.reasonCode()))return List.of();
        var regime=research.basketRegime(clock.instant());
        if(regime==null)return List.of();
        List<String> strategies="RANGE".equals(regime.kind())?List.of("strategy.STR-196","strategy.STR-197","strategy.STR-198")
            :List.of("strategy.STR-192","strategy.STR-193");
        return strategies.stream().map(id->new Signal(id,regime.bar(),regime.anchor())).toList();
    }
    private CustomerMindFnoPaperCycleService.CycleResult closeIfNeeded(UUID owner,UUID room,Wallet wallet,Basket b,Instant now,Instant lease){
        var rows=jdbc.sql("SELECT instrument_key,option_type,strike,signed_quantity FROM mind_option_paper_basket_leg WHERE basket_id=:id ORDER BY instrument_key")
            .param("id",b.id()).query((rs,i)->new Holding(rs.getString(1),rs.getString(2),rs.getBigDecimal(3),rs.getInt(4))).list();
        if(MindOptionSettlementController.expired(b.expiry(),now))
            return settle(owner,room,wallet,b,rows,now,lease);
        if(!calendar.isInsideFnoSession(now))
            return result(now,room,"HOLD","BASKET_SESSION_CLOSED",b.strategy(),null,null,null);
        List<Quoted> quotes=new ArrayList<>();for(var row:rows){var q=quote(row,false);if(q==null)return result(now,room,"HOLD","BASKET_EXIT_QUOTE_UNAVAILABLE",b.strategy(),null,null,null);quotes.add(q);}
        if(!coherent(quotes,clock.instant()))return result(now,room,"HOLD","BASKET_EXIT_QUOTES_STALE",b.strategy(),null,null,null);
        var legs=quotes.stream().map(Quoted::leg).toList();FnoBasketPayoff.validate(legs);
        var exit=FnoBasketPayoff.cash(legs,true);long pnl=Math.addExact(b.entryNet(),exit.net());
        var local=clock.instant().atZone(IST);
        boolean cutoff=(!"SWING".equals(wallet.focus())||b.expiry().equals(local.toLocalDate()))&&!local.toLocalTime().isBefore(LocalTime.of(15,15));
        if(!cutoff&&!CustomerMindFnoPaperCycleService.shouldExit(b.locked(),pnl,false,false))return result(now,room,"HOLD","BASKET_TARGET_STOP_NOT_REACHED",b.strategy(),null,null,null);
        long cash=Math.addExact(wallet.cash(),Math.addExact(b.locked(),pnl));
        if(cash<0)return result(now,room,"BLOCKED","BASKET_EXIT_CASH_DEFICIT",b.strategy(),null,null,null);
        if(!leaseValid(owner,room,lease))return result(now,room,"BLOCKED","BASKET_LEASE_EXPIRED",b.strategy(),null,null,null);
        for(var q:quotes){var l=q.leg();jdbc.sql("""
            UPDATE mind_option_paper_basket_leg SET exit_price=:price,exit_exchange_at=:exchange,exit_observed_at=:observed
            WHERE basket_id=:id AND instrument_key=:key AND exit_price IS NULL
            """).param("id",b.id()).param("key",l.key()).param("price",l.quantity()>0?l.bid():l.ask())
            .param("exchange",java.sql.Timestamp.from(q.exchange())).param("observed",java.sql.Timestamp.from(q.observed())).update();}
        jdbc.sql("""
            UPDATE mind_option_paper_basket SET closed_at=:at,exit_flow_paise=:flow,exit_fees_paise=:fees,realized_pnl_paise=:pnl WHERE id=:id AND closed_at IS NULL
            """).param("id",b.id()).param("at",java.sql.Timestamp.from(now)).param("flow",exit.flow()).param("fees",exit.fees()).param("pnl",pnl).update();
        updateWallet(owner,room,cash,pnl);
        return result(now,room,"FILLED_PENDING_AUDIT","BASKET_ATOMIC_EXIT","EXIT",b.strategy(),b.id(),pnl,cash);
    }
    private CustomerMindFnoPaperCycleService.CycleResult settle(UUID owner,UUID room,Wallet wallet,Basket b,List<Holding> rows,Instant now,Instant lease){
        var spot=jdbc.sql("SELECT underlying_price FROM mind_option_nifty_settlement WHERE expiry=:expiry AND recorded_at<=:now")
            .param("expiry",b.expiry()).param("now",java.sql.Timestamp.from(now)).query(BigDecimal.class).optional();
        if(spot.isEmpty())return result(now,room,"BLOCKED","BASKET_EXPIRY_SETTLEMENT_REQUIRED",b.strategy(),null,null,null);
        var legs=rows.stream().map(h->new FnoBasketPayoff.SettlementLeg(h.type(),h.strike(),h.quantity())).toList();
        var exit=FnoBasketPayoff.settle(legs,spot.get());
        long pnl=Math.addExact(b.entryNet(),exit.net());
        long cash=Math.addExact(wallet.cash(),Math.addExact(b.locked(),pnl));
        if(cash<0)return result(now,room,"BLOCKED","BASKET_EXIT_CASH_DEFICIT",b.strategy(),null,null,null);
        if(!leaseValid(owner,room,lease))return result(now,room,"BLOCKED","BASKET_LEASE_EXPIRED",b.strategy(),null,null,null);
        for(var h:rows){
            var price=FnoBasketPayoff.intrinsic(new FnoBasketPayoff.SettlementLeg(h.type(),h.strike(),h.quantity()),spot.get());
            if(jdbc.sql("""
                UPDATE mind_option_paper_basket_leg SET exit_price=:price
                WHERE basket_id=:id AND instrument_key=:key AND exit_price IS NULL
                """).param("id",b.id()).param("key",h.key()).param("price",price).update()!=1)
                throw new IllegalStateException("BASKET_SETTLEMENT_LEG_MISMATCH");
        }
        if(jdbc.sql("""
            UPDATE mind_option_paper_basket SET closed_at=:at,settlement_expiry=:expiry,
              exit_flow_paise=:flow,exit_fees_paise=:fees,realized_pnl_paise=:pnl
            WHERE id=:id AND closed_at IS NULL
            """).param("id",b.id()).param("expiry",b.expiry()).param("at",java.sql.Timestamp.from(now))
            .param("flow",exit.flow()).param("fees",exit.fees()).param("pnl",pnl).update()!=1)
            throw new IllegalStateException("BASKET_SETTLEMENT_UPDATE_FAILED");
        updateWallet(owner,room,cash,pnl);
        return result(now,room,"FILLED_PENDING_AUDIT","BASKET_ATTESTED_EXPIRY_SETTLEMENT","EXIT",b.strategy(),b.id(),pnl,cash);
    }
    private Quoted quote(Holding h,boolean entering){
        if(h.key()==null||!h.key().matches("NSE_FO\\|[A-Za-z0-9._-]{1,64}"))return null;
        var got=feed.eligiblePaperQuote(h.key());if(got.isEmpty())return null;var q=got.get();
        if(!h.key().equals(q.instrumentKey())||q.bid()==null||q.ask()==null||q.bid().signum()<=0||q.ask().compareTo(q.bid())<0
            ||entering&&!FnoPaperOptionEntrySpread.acceptable(q.bid(),q.ask()))return null;
        return new Quoted(new FnoBasketPayoff.Leg(h.key(),h.type(),h.strike(),h.quantity(),q.bid(),q.ask()),q.exchangeAt(),q.observedAt());
    }
    private boolean coherent(List<Quoted> quotes,Instant now){
        if(quotes.isEmpty())return false;Instant earliest=now, latest=Instant.MIN;
        for(var q:quotes){if(q.exchange()==null||q.observed()==null||q.exchange().isAfter(q.observed())||q.observed().isAfter(now)
                ||Duration.between(q.exchange(),now).compareTo(Duration.ofSeconds(15))>0||!calendar.isInsideFnoSession(q.exchange()))return false;
            earliest=earliest.isBefore(q.exchange())?earliest:q.exchange();latest=latest.isAfter(q.exchange())?latest:q.exchange();}
        return Duration.between(earliest,latest).compareTo(Duration.ofSeconds(5))<=0;
    }
    private boolean leaseValid(UUID owner,UUID room,Instant lease){return jdbc.sql("""
        SELECT EXISTS(SELECT 1 FROM mind_fno_paper_automation WHERE room_id=:room AND user_id=:owner AND enabled=TRUE AND lease_until=:lease AND lease_until>clock_timestamp())
        """).param("room",room).param("owner",owner).param("lease",java.sql.Timestamp.from(lease)).query(Boolean.class).single();}
    private void updateWallet(UUID owner,UUID room,long cash,long pnl){if(jdbc.sql("""
        UPDATE customer_paper_account SET available_cash_paise=:cash,realized_pnl_paise=realized_pnl_paise+:pnl,ledger_version=ledger_version+1,updated_at=NOW()
        WHERE room_id=:room AND user_id=:owner
        """).param("room",room).param("owner",owner).param("cash",cash).param("pnl",pnl).update()!=1)throw new IllegalStateException("BASKET_WALLET_UPDATE_FAILED");}
    private static CustomerMindFnoPaperCycleService.CycleResult result(Instant at,UUID room,String status,String reason,String strategy,UUID id,Long pnl,Long cash){return result(at,room,status,reason,"NONE",strategy,id,pnl,cash);}
    private static CustomerMindFnoPaperCycleService.CycleResult result(Instant at,UUID room,String status,String reason,String action,String strategy,UUID id,Long pnl,Long cash){
        return new CustomerMindFnoPaperCycleService.CycleResult("mind.fno-basket-paper.v1",at,room,status,reason,action,strategy,null,id,pnl,cash,null,null,false);
    }
}
