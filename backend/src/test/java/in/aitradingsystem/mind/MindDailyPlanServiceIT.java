package in.aitradingsystem.mind;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.UserAccountStore;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class MindDailyPlanServiceIT extends AbstractPostgresIT {
    private static final Instant NOW=Instant.parse("2026-11-12T05:00:10Z");
    private static final LocalDate DAY=LocalDate.of(2026,11,12);
    @Autowired JdbcClient jdbc;
    @Autowired UserAccountStore users;
    @Autowired in.aitradingsystem.tradingrooms.CustomerPaperWalletService wallets;
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final MindEquityForwardPaperService forward=mock(MindEquityForwardPaperService.class);

    private UUID owner(){
        var s=UUID.randomUUID();
        UUID owner=users.createUser("plan-"+s,"Plan","plan-"+s+"@example.test","test:customer").id();
        when(forward.owner("sub")).thenReturn(Optional.of(owner));when(forward.paperMode()).thenReturn(true);
        when(calendar.isInsideFnoSession(any())).thenReturn(true);when(calendar.isTradingDay(any())).thenReturn(true);
        return owner;
    }
    private MindDailyPlanService service(Instant at,boolean enabled){
        return new MindDailyPlanService(jdbc,forward,calendar,Clock.fixed(at,ZoneOffset.UTC),"sub",enabled);
    }
    private UUID trade(UUID owner,String symbol,String strategy,Instant entry,String price,String stop,String target){
        UUID signal=UUID.randomUUID(),catalogue=UUID.randomUUID();
        long instrument=Math.abs(signal.getMostSignificantBits()%1_000_000_000L);
        Instant bar=entry.minusSeconds(310);
        jdbc.sql("""
            INSERT INTO mind_live_research_signal(signal_id,instrument_id,catalogue_version,exchange,trading_symbol,strategy_id,direction,
                candle_interval,candle_at,evaluated_at,expires_at,reference_price,invalidation_price,target_price,data_provider,
                source_tag,source_digest,evaluator_revision,recorded_at)
            VALUES(:id,:instrument,:catalogue,'NSE',:symbol,:strategy,'LONG','FIVE_MINUTE',:bar,:evaluated,:expires,:price,:stop,:target,
                'UPSTOX','TEST_FIXTURE',:digest,:revision,:recorded)
            """).param("id",signal).param("instrument",instrument).param("catalogue",catalogue).param("symbol",symbol).param("strategy",strategy)
            .param("bar",Timestamp.from(bar)).param("evaluated",Timestamp.from(bar.plusSeconds(300))).param("expires",Timestamp.from(bar.plusSeconds(600)))
            .param("price",new BigDecimal(price)).param("stop",new BigDecimal(stop)).param("target",new BigDecimal(target))
            .param("digest","b".repeat(64)).param("revision","a".repeat(40)).param("recorded",Timestamp.from(entry.minusSeconds(5))).update();
        jdbc.sql("""
            INSERT INTO mind_equity_forward_paper(owner_id,signal_id,instrument_id,strategy_id,direction,provider,catalogue_version,
                evaluator_revision,entry_at,entry_tick_at,entry_price,entry_fee,stop_price,target_price)
            VALUES(:owner,:id,:instrument,:strategy,'LONG','UPSTOX',:catalogue,:revision,:at,:at,:price,0.5,:stop,:target)
            """).param("owner",owner).param("id",signal).param("instrument",instrument).param("strategy",strategy).param("catalogue",catalogue)
            .param("revision","a".repeat(40)).param("at",Timestamp.from(entry)).param("price",new BigDecimal(price))
            .param("stop",new BigDecimal(stop)).param("target",new BigDecimal(target)).update();
        jdbc.sql("INSERT INTO market_last_tick(instrument_id,session_date,ltp,prev_close,exchange_at) VALUES(:instrument,:day,:price,:price,:at)")
            .param("instrument",instrument).param("day",entry.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate()).param("price",new BigDecimal(price))
            .param("at",Timestamp.from(entry)).update();
        return signal;
    }
    private void exit(UUID owner,UUID signal,Instant at,String price,String net){
        jdbc.sql("""
            UPDATE mind_equity_forward_paper SET exit_at=:at,exit_tick_at=:at,exit_price=:price,exit_fee=0.5,net_pnl=:net,exit_reason='TARGET'
            WHERE owner_id=:owner AND signal_id=:id
            """).param("at",Timestamp.from(at)).param("price",new BigDecimal(price)).param("net",new BigDecimal(net))
            .param("owner",owner).param("id",signal).update();
    }
    private List<String> symbols(UUID owner){
        return jdbc.sql("SELECT symbol FROM mind_daily_plan_trade WHERE owner_id=:owner ORDER BY symbol").param("owner",owner).query(String.class).list();
    }

    @Test void takesFreshWorthwhileTradesAndReportsTheDayAfterCharges(){
        UUID owner=owner();
        UUID good=trade(owner,"GOOD-EQ","STR-001",NOW.minusSeconds(3),"1000","980","1060");
        trade(owner,"STALE-EQ","STR-001",NOW.minusSeconds(60),"1000","980","1060");
        trade(owner,"THIN-EQ","STR-001",NOW.minusSeconds(3),"1000","998","1003");
        service(NOW,true).poll();service(NOW,true).poll();
        assertThat(symbols(owner)).containsExactly("GOOD-EQ");
        exit(owner,good,NOW.plusSeconds(600),"1060","59");
        var later=service(NOW.plusSeconds(605),true);
        later.poll();
        var state=later.state(owner,DAY);
        assertThat(state.openValue()).isZero();
        assertThat(state.realized()).isBetween(96_000L,98_000L); // 17 shares x Rs 60, less charges
        when(calendar.isInsideFnoSession(any())).thenReturn(false);
        var evening=service(Instant.parse("2026-11-12T10:30:30Z"),true);
        evening.finishDay();evening.finishDay();
        var notes=jdbc.sql("SELECT message FROM customer_notification WHERE user_id=:owner AND title='Your ₹1,00,000 today'")
            .param("owner",owner).query(String.class).list();
        assertThat(notes).hasSize(1);
        assertThat(notes.getFirst()).contains("(+1.0%) on ₹1,00,000","1 trade, 1 profitable","Not reached today","Benchmark reached: 0","Paper money");
        assertThat(jdbc.sql("SELECT count(*) FROM customer_notification WHERE user_id=:owner").param("owner",owner).query(Integer.class).single()).isEqualTo(3);
    }
    @Test void takesOneNiftyCallButNoSpreadAndClosesWithIt(){
        UUID owner=owner(),room=UUID.randomUUID(),basket=UUID.randomUUID();
        jdbc.sql("UPDATE app_user SET role='CUSTOMER' WHERE id=:owner").param("owner",owner).update();
        jdbc.sql("""
            INSERT INTO customer_trading_room(id,user_id,name,focus,planned_budget_inr,risk_preference,mode,market_scope,status)
            VALUES(:room,:owner,'Options Intraday','INTRADAY',100000,'BALANCED','PAPER','FNO','DRAFT')
            """).param("room",room).param("owner",owner).update();
        wallets.activate(owner,room);
        basket(owner,room,UUID.randomUUID(),"strategy.STR-185","v1:DIRECTIONAL:1500:800:1000:500",770_000,540_000,-65);
        basket(owner,room,basket,"strategy.STR-181","v1:LONG_PREMIUM:100000:2500:100000:100000",1_000_000,-990_000,65);
        basket(owner,room,UUID.randomUUID(),"strategy.STR-182","v1:LONG_PREMIUM:100000:2500:100000:100000",900_000,-890_000,65);
        jdbc.sql("UPDATE mind_option_paper_basket SET expiry=:day WHERE user_id=:owner").param("day",DAY).param("owner",owner).update();
        service(NOW,true).poll();
        assertThat(symbols(owner)).isEmpty(); // nothing that expires today
        jdbc.sql("UPDATE mind_option_paper_basket SET expiry=DATE '2026-11-17' WHERE user_id=:owner").param("owner",owner).update();
        service(NOW,true).poll();
        var rows=jdbc.sql("SELECT strategy_id,value_paise,planned_loss_paise FROM mind_daily_plan_trade WHERE owner_id=:owner").param("owner",owner).query().listOfRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("value_paise",rows.getFirst().get("strategy_id").equals("strategy.STR-181")?1_000_000L:900_000L);
        UUID taken=jdbc.sql("SELECT source_id FROM mind_daily_plan_trade WHERE owner_id=:owner").param("owner",owner).query(UUID.class).single();
        jdbc.sql("""
            UPDATE mind_option_paper_basket SET closed_at=:at,exit_flow_paise=1100000,exit_fees_paise=6000,realized_pnl_paise=87500 WHERE id=:id
            """).param("at",Timestamp.from(NOW.plusSeconds(60))).param("id",taken).update();
        var later=service(NOW.plusSeconds(65),true);later.poll();
        assertThat(later.state(owner,DAY).realized()).isEqualTo(87_500L);
    }
    private void basket(UUID owner,UUID room,UUID id,String strategy,String profile,long maxLoss,long flow,int quantity){
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,locked_paise,entry_flow_paise,entry_fees_paise,
                created_at,entry_regime,exit_profile,underlying_key,underlying_symbol,planned_max_loss_paise)
            VALUES(:id,:room,:owner,:strategy,:at,DATE '2026-11-17',:loss,:flow,3000,:at,'TREND_UP',:profile,'NSE_INDEX|Nifty 50','NIFTY',:loss)
            """).param("id",id).param("room",room).param("owner",owner).param("strategy",strategy).param("loss",maxLoss).param("flow",flow)
            .param("profile",profile).param("at",Timestamp.from(NOW.minusSeconds(3))).update();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,signed_quantity,entry_price,
                entry_exchange_at,entry_observed_at,expiry,entry_half_spread_paise)
            VALUES(:id,:key,'PE',25500,:quantity,150,:at,:at,DATE '2026-11-17',300)
            """).param("id",id).param("key","NSE_FO|"+strategy.substring(strategy.length()-3)).param("quantity",quantity)
            .param("at",Timestamp.from(NOW.minusSeconds(3))).update();
    }
    @Test void oneStockBeforeTenFifteenAndOnePerStrategyAfter(){
        UUID owner=owner();
        Instant early=Instant.parse("2026-11-12T04:30:10Z"),later=NOW;
        trade(owner,"EARLY1-EQ","STR-003",early.minusSeconds(3),"1000","990","1060");
        trade(owner,"EARLY2-EQ","STR-004",early.minusSeconds(3),"1000","990","1060");
        service(early,true).poll();
        assertThat(symbols(owner)).hasSize(1);
        String used=jdbc.sql("SELECT strategy_id FROM mind_daily_plan_trade WHERE owner_id=:owner").param("owner",owner).query(String.class).single();
        jdbc.sql("UPDATE mind_daily_plan_trade SET exit_at=:at,charges_paise=0,net_pnl_paise=0 WHERE owner_id=:owner").param("at",Timestamp.from(early.plusSeconds(60))).param("owner",owner).update();
        trade(owner,"FIRST-EQ","STR-001",NOW.minusSeconds(3),"1000","990","1060");
        trade(owner,"SAME-EQ",used,later.minusSeconds(3),"1000","990","1060");
        service(later,true).poll();
        assertThat(symbols(owner)).hasSize(2).contains("FIRST-EQ").doesNotContain("SAME-EQ");
    }
    @Test void leavesAStockThatAlreadyJumped(){
        UUID owner=owner();
        UUID jumped=trade(owner,"JUMP-EQ","STR-001",NOW.minusSeconds(3),"1000","980","1060");
        jdbc.sql("""
            UPDATE market_last_tick SET prev_close=950 WHERE instrument_id=(SELECT instrument_id FROM mind_equity_forward_paper WHERE signal_id=:id)
            """).param("id",jumped).update();
        service(NOW,true).poll();
        assertThat(symbols(owner)).isEmpty();
    }
    @Test void skipsStrategiesThatDidWorseThanAverageOnEarlierDays(){
        UUID owner=owner();
        for(int i=0;i<30;i++){
            Instant past=NOW.minus(Duration.ofDays(1)).plusSeconds(i);
            exit(owner,trade(owner,"OLD"+i+"-EQ","STR-001",past,"1000","980","1060"),past.plusSeconds(60),"980","-21");
            exit(owner,trade(owner,"NEW"+i+"-EQ","STR-002",past,"1000","980","1060"),past.plusSeconds(60),"1010","9");
        }
        trade(owner,"WEAK-EQ","STR-001",NOW.minusSeconds(3),"1000","980","1060");
        trade(owner,"STRONG-EQ","STR-002",NOW.minusSeconds(3),"1000","980","1060");
        service(NOW,true).poll();
        assertThat(symbols(owner)).containsExactly("STRONG-EQ");
    }
    @Test void doesNothingWhenSwitchedOff(){
        UUID owner=owner();
        trade(owner,"GOOD-EQ","STR-001",NOW.minusSeconds(3),"1000","980","1060");
        service(NOW,false).poll();
        assertThat(symbols(owner)).isEmpty();
    }
}
