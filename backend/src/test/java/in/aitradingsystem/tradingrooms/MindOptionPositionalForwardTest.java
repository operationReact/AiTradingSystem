package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSession;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MindOptionPositionalForwardTest {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final LocalDate MONDAY=LocalDate.of(2026,12,21);
    private static final LocalDate FRIDAY=MONDAY.minusDays(3);
    private static final Instant NOW=MONDAY.atTime(10,0).atZone(IST).toInstant();
    private static final Instant FRIDAY_CLOSE=FRIDAY.atTime(15,30).atZone(IST).toInstant();
    private static MarketSessionCalendar calendar(){
        MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
        when(calendar.isTradingDay(any(LocalDate.class))).thenAnswer(inv->{
            LocalDate d=inv.getArgument(0);
            return d.getDayOfWeek()!=DayOfWeek.SATURDAY&&d.getDayOfWeek()!=DayOfWeek.SUNDAY;
        });
        when(calendar.session(any(LocalDate.class))).thenAnswer(inv->{
            LocalDate d=inv.getArgument(0);
            return new MarketSession(d,d.atTime(9,15).atZone(IST),d.atTime(15,30).atZone(IST),true);
        });
        when(calendar.isInsideFnoSession(NOW)).thenReturn(true);
        return calendar;
    }
    @Test void positionalUsesPreviousTradingSessionNotIntradayFiveMinuteBar(){
        var cal=calendar();
        assertThat(MindOptionForwardPlan.positionalFresh(NOW.minusSeconds(10),FRIDAY_CLOSE,NOW,cal)).isTrue();
        assertThat(MindOptionForwardPlan.fresh(NOW.minusSeconds(10),FRIDAY_CLOSE,NOW)).isFalse();
        assertThat(MindOptionForwardPlan.positionalFresh(NOW.minusSeconds(90),FRIDAY_CLOSE,NOW,cal)).isFalse();
        assertThat(MindOptionForwardPlan.positionalFresh(NOW.minusSeconds(10),NOW.minusSeconds(60),NOW,cal)).isFalse();
        assertThat(MindOptionForwardPlan.positionalFresh(NOW.minusSeconds(10),FRIDAY_CLOSE.minus(Duration.ofDays(1)),NOW,cal)).isFalse();
        assertThat(MindOptionForwardPlan.positionalFresh(NOW.plusSeconds(1),FRIDAY_CLOSE,NOW,cal)).isFalse();
        assertThat(MindOptionForwardPlan.positionalFresh(NOW.minusSeconds(10),FRIDAY_CLOSE,NOW.plusSeconds(5),cal)).isFalse();
    }
    @Test void newVerifiedDailyRegimeCanCloseExistingOvernightPosition(){
        var cal=calendar();
        Instant entered=FRIDAY_CLOSE.minusSeconds(3600);
        String strategy="strategy.STR-181",regime="TREND_UP",reason="REGIME_NOT_MATCHED: TREND_DOWN";
        assertThat(MindOptionExitPolicy.adversePositional(strategy,regime,reason,FRIDAY_CLOSE,NOW.minusSeconds(30),entered,NOW,cal)).isTrue();
        assertThat(MindOptionExitPolicy.adversePositional(strategy,regime,reason,FRIDAY_CLOSE,NOW.minusSeconds(30),NOW.minusSeconds(60),NOW,cal)).isFalse();
        assertThat(MindOptionExitPolicy.adversePositional(strategy,regime,reason,FRIDAY_CLOSE,NOW.minusSeconds(601),entered,NOW,cal)).isFalse();
        assertThat(MindOptionExitPolicy.adversePositional(strategy,regime,"OPTION_CHAIN_OR_GREEKS_UNAVAILABLE",FRIDAY_CLOSE,NOW.minusSeconds(30),entered,NOW,cal)).isFalse();
    }
    @Test void stockOptionsExitOnPriorTradingDayEvenAcrossWeekendOrHoliday(){
        var cal=calendar();
        assertThat(MindOptionForwardPlan.physicalCutoff(MONDAY,FRIDAY.atTime(15,14).atZone(IST),cal)).isFalse();
        assertThat(MindOptionForwardPlan.physicalCutoff(MONDAY,FRIDAY.atTime(15,15).atZone(IST),cal)).isTrue();
        assertThat(MindOptionForwardPlan.physicalCutoff(MONDAY,MONDAY.atTime(9,15).atZone(IST),cal)).isTrue();
        when(cal.isTradingDay(FRIDAY)).thenReturn(false);
        assertThat(MindOptionForwardPlan.physicalCutoff(MONDAY,FRIDAY.minusDays(1).atTime(15,15).atZone(IST),cal)).isTrue();
    }
}
