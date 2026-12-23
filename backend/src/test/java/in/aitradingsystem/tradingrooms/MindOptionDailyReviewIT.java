package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.UserAccountStore;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class MindOptionDailyReviewIT extends AbstractPostgresIT {
    private static final Instant EVENING=Instant.parse("2026-11-16T10:35:00Z");
    private static final MindOptionDailyReview.Setup CONDOR=new MindOptionDailyReview.Setup("strategy.STR-196","NSE_INDEX|Nifty 50","NIFTY","RANGE");
    @Autowired JdbcClient jdbc;
    @Autowired UserAccountStore users;
    @Autowired CustomerPaperWalletService wallets;
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);

    @Test void explainsResultCostAndNextStepInPlainWords(){
        var text=MindOptionDailyReview.message(List.of(
                new MindOptionDailyReview.Trade(CONDOR,-2_410_800,1_961_100,"OPTIONS_STOP_LOSS"),
                new MindOptionDailyReview.Trade(new MindOptionDailyReview.Setup("strategy.STR-181","NSE_INDEX|Nifty 50","NIFTY","TREND_UP"),50_000,10_000,"OPTIONS_INTRADAY_OR_EXPIRY_CUTOFF")),
            Map.of("MIND_STRATEGY_ALREADY_OPEN",3),List.of(CONDOR));
        assertThat(text).contains("from 2 trades, 1 profitable","Best: ","in a rising market, ₹500 (1 trade)","1 stop-loss","1 end of day",
            "3 already open","one trial a day").contains("Result: -₹23,608").contains("Trading cost: ₹19,711").contains("Before cost: -₹3,897");
        assertThat(text).doesNotContain("STR-196").doesNotContain("OPTIONS_");
    }
    @Test void saysSoWhenNothingTradedOrNothingIsHeldBack(){
        assertThat(MindOptionDailyReview.message(List.of(),Map.of(),List.of()))
            .contains("No options trades closed today.","nothing is held back");
    }
    @Test void writesOneReviewPerRoomAndNamesTheLosingSetup(){
        var suffix=UUID.randomUUID();
        UUID owner=users.createUser("review-"+suffix,"Review","review-"+suffix+"@example.test","test:customer").id();
        jdbc.sql("UPDATE app_user SET role='CUSTOMER' WHERE id=:owner").param("owner",owner).update();
        UUID room=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO customer_trading_room(id,user_id,name,focus,planned_budget_inr,risk_preference,mode,market_scope,status)
            VALUES(:room,:owner,'Review room','INTRADAY',100000,'BALANCED','PAPER','FNO','DRAFT')
            """).param("room",room).param("owner",owner).update();
        wallets.activate(owner,room);
        for(int i=0;i<MindOptionOutcomeGate.MIN_OUTCOMES;i++){
            var at=Instant.parse("2026-11-16T04:30:00Z").plusSeconds(600L*i);
            jdbc.sql("""
                INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,locked_paise,entry_flow_paise,
                    entry_fees_paise,created_at,entry_regime,exit_profile,closed_at,exit_flow_paise,exit_fees_paise,
                    realized_pnl_paise,underlying_key,underlying_symbol,monitor_reason)
                VALUES(:id,:room,:owner,'strategy.STR-196',:at,DATE '2026-11-26',10000,100,1,:at,'RANGE',:profile,:closed,-50,1,-1000,
                    'NSE_INDEX|Nifty 50','NIFTY','OPTIONS_STOP_LOSS')
                """).param("id",UUID.randomUUID()).param("room",room).param("owner",owner).param("at",Timestamp.from(at))
                .param("closed",Timestamp.from(at.plusSeconds(60))).param("profile",MindOptionExitPolicy.RANGE.snapshot()).update();
        }
        when(calendar.isTradingDay(any())).thenReturn(true);
        var review=new MindOptionDailyReview(jdbc,calendar,Clock.fixed(EVENING,ZoneOffset.UTC));
        review.review();review.review();
        var rows=jdbc.sql("SELECT engine,kind,message FROM customer_notification WHERE user_id=:owner AND title=:title")
            .param("owner",owner).param("title",MindOptionDailyReview.TITLE).query().listOfRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("engine","OPTIONS_INTRADAY").containsEntry("kind","DAILY");
        assertThat((String)rows.getFirst().get("message")).contains("8 trades, 0 profitable","No setup made money","one trial a day","NIFTY in a sideways market");
    }
    @Test void staysSilentOnHolidays(){
        when(calendar.isTradingDay(any())).thenReturn(false);
        var untouched=mock(JdbcClient.class);
        new MindOptionDailyReview(untouched,calendar,Clock.fixed(EVENING,ZoneOffset.UTC)).review();
        verifyNoInteractions(untouched);
    }
}
