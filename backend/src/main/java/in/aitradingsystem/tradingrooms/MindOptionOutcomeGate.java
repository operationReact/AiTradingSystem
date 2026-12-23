package in.aitradingsystem.tradingrooms;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Lets PAPER results decide whether an option strategy may trade again, not only its order in the queue.
 * A strategy that keeps losing after costs, on the same index in the same market type, is paused down to
 * one trial a day, so it still gathers evidence and can earn its way back. Sizing and exits never change.
 * The thresholds are uncalibrated PAPER hypotheses.
 */
final class MindOptionOutcomeGate {
    static final String PAUSED="MIND_LEARNING_PAUSED_LOSING_STRATEGY";
    static final String COOLING_OFF="MIND_COOLING_OFF_AFTER_STOP";
    static final int RECENT=20, MIN_OUTCOMES=8;
    static final double LOSING_RETURN=-0.02;
    static final Duration COOL_OFF=Duration.ofMinutes(30);
    /** Stops fired on trading costs alone in this window, so its results say nothing about a strategy. */
    static final Instant UNRELIABLE_FROM=Instant.parse("2026-12-17T00:00:00Z");
    static final Instant UNRELIABLE_UNTIL=Instant.parse("2026-12-23T09:30:00Z");
    private MindOptionOutcomeGate(){}

    static boolean losing(List<Double> returns){
        return returns.size()>=MIN_OUTCOMES
            &&returns.stream().mapToDouble(Double::doubleValue).average().orElse(0)<=LOSING_RETURN;
    }

    /** Latest cost-inclusive results of one setup, as a share of the money at risk. */
    static List<Double> recentReturns(JdbcClient jdbc,UUID owner,UUID room,String strategy,String underlying,String regime,Instant now){
        return jdbc.sql("""
            SELECT realized_pnl_paise::double precision/locked_paise FROM mind_option_paper_basket
            WHERE room_id=:room AND user_id=:owner AND strategy_id=:strategy AND underlying_key=:underlying
              AND entry_regime=:regime AND closed_at<=:now AND realized_pnl_paise IS NOT NULL AND locked_paise>0
              AND NOT (created_at>=:badFrom AND created_at<:badUntil)
            ORDER BY closed_at DESC,id DESC LIMIT :recent
            """).param("room",room).param("owner",owner).param("strategy",strategy).param("underlying",underlying)
            .param("regime",regime).param("now",Timestamp.from(now)).param("badFrom",Timestamp.from(UNRELIABLE_FROM))
            .param("badUntil",Timestamp.from(UNRELIABLE_UNTIL)).param("recent",RECENT).query(Double.class).list();
    }

    /** Null when the strategy may trade; otherwise the reason it is skipped. */
    static String verdict(JdbcClient jdbc,UUID owner,UUID room,String strategy,String underlying,String regime,Instant now){
        boolean stopped=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner
              AND strategy_id=:strategy AND underlying_key=:underlying AND monitor_reason='OPTIONS_STOP_LOSS'
              AND closed_at>:since AND closed_at<=:now)
            """).param("room",room).param("owner",owner).param("strategy",strategy).param("underlying",underlying)
            .param("since",Timestamp.from(now.minus(COOL_OFF))).param("now",Timestamp.from(now)).query(Boolean.class).single();
        if(stopped)return COOLING_OFF;
        var returns=recentReturns(jdbc,owner,room,strategy,underlying,regime,now);
        if(!losing(returns))return null;
        var ist=ZoneId.of("Asia/Kolkata");
        boolean triedToday=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner
              AND strategy_id=:strategy AND underlying_key=:underlying AND entry_regime=:regime AND created_at>=:day)
            """).param("room",room).param("owner",owner).param("strategy",strategy).param("underlying",underlying)
            .param("regime",regime).param("day",Timestamp.from(now.atZone(ist).toLocalDate().atStartOfDay(ist).toInstant()))
            .query(Boolean.class).single();
        return triedToday?PAUSED:null;
    }
}
