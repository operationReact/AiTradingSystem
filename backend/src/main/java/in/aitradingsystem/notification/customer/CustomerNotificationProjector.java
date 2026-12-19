package in.aitradingsystem.notification.customer;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Queries committed receipts, never invoked in the trade transaction. Unique source keys
 * make overlapping workers/restarts harmless. No synthetic orders or market data. */
@Component
public class CustomerNotificationProjector {
    private final JdbcClient jdbc;
    private final Clock clock;
    private final MarketSessionCalendar calendar;
    private final String ownerSubject;
    private in.aitradingsystem.provider.upstox.UpstoxFnoAutoMarketFeed autoFeed;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setAutoFeed(in.aitradingsystem.provider.upstox.UpstoxFnoAutoMarketFeed autoFeed){this.autoFeed=autoFeed;}
    public CustomerNotificationProjector(JdbcClient jdbc,Clock clock,MarketSessionCalendar calendar,
        @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject){
        this.jdbc=jdbc;this.clock=clock;this.calendar=calendar;this.ownerSubject=ownerSubject;
    }
    private static final String INSERT="""
        INSERT INTO customer_notification(user_id,dedupe_key,engine,kind,title,message,occurred_at,room_id,entity_id,symbol,strategy,source_at)
        """;
    void project(){
        // Time bounds: new inbox starts at installation; lifecycle recovery covers 48h.
        jdbc.sql(INSERT+"""
            SELECT e.user_id,'fno:'||e.id,
              CASE r.focus WHEN 'INTRADAY' THEN 'OPTIONS_INTRADAY' ELSE 'OPTIONS_POSITIONAL' END,
              CASE WHEN e.status<>'FILLED_RECONCILED' THEN 'SYSTEM' WHEN e.action='ENTER' THEN 'ENTRY' WHEN e.action='EXIT' THEN 'EXIT' ELSE 'ADJUST' END,
              CASE WHEN e.status<>'FILLED_RECONCILED' THEN 'Options execution needs review' WHEN e.action='ENTER' THEN 'Options position opened'
                   WHEN e.action='EXIT' THEN 'Options position closed' ELSE 'Options position adjusted' END,
              CASE WHEN e.status<>'FILLED_RECONCILED' THEN 'Execution or reconciliation is not confirmed. Review the room before taking action.'
                ELSE COALESCE(b.underlying_symbol,e.instrument_key,'Options')||' · '||COALESCE(e.strategy_id,'Strategy')||
                  CASE WHEN e.action='EXIT' AND e.realized_pnl_delta_paise IS NOT NULL THEN ' · Net P&L ₹'||(e.realized_pnl_delta_paise/100.0)::numeric(20,2)::text ELSE '' END||
                  ' · Virtual trading · '||replace(e.reason_code,'_',' ') END,
              e.evaluated_at,e.room_id,e.fill_id::text,COALESCE(b.underlying_symbol,e.instrument_key),e.strategy_id,e.evaluated_at
            FROM mind_fno_paper_cycle_event e JOIN customer_trading_room r ON r.id=e.room_id AND r.user_id=e.user_id
            LEFT JOIN mind_option_paper_basket b ON b.id=e.fill_id AND b.user_id=e.user_id
            WHERE e.created_at>=greatest(now()-interval '48 hours',(SELECT started_at FROM customer_notification_epoch))
              AND (e.action IN ('ENTER','EXIT','ADJUST') AND e.status='FILLED_RECONCILED'
                    OR e.status IN ('UNKNOWN','FILLED_AUDIT_MISMATCH','FILLED_AUDIT_UNKNOWN'))
              AND NOT EXISTS(SELECT 1 FROM customer_notification n WHERE n.user_id=e.user_id AND n.dedupe_key='fno:'||e.id)
            ORDER BY e.created_at LIMIT 500 ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).update();
        jdbc.sql(INSERT+"""
            SELECT p.owner_id,'equity:'||p.signal_id||':'||v.kind,'EQUITY_INTRADAY',v.kind,
              CASE v.kind WHEN 'ENTRY' THEN 'Equity position opened' ELSE 'Equity position closed' END,
              s.trading_symbol||' · '||p.strategy_id||' · Virtual forward test'||
                CASE WHEN v.kind='EXIT' THEN ' · Net P&L ₹'||round(p.net_pnl,2)::text||' · '||replace(p.exit_reason,'_',' ') ELSE '' END,
              v.at,NULL,p.signal_id::text,s.trading_symbol,p.strategy_id,v.at
            FROM mind_equity_forward_paper p JOIN mind_live_research_signal s ON s.signal_id=p.signal_id
              CROSS JOIN LATERAL (VALUES ('ENTRY',p.entry_at),('EXIT',p.exit_at)) v(kind,at)
            WHERE v.at>=greatest(now()-interval '48 hours',(SELECT started_at FROM customer_notification_epoch))
              AND NOT EXISTS(SELECT 1 FROM customer_notification n WHERE n.user_id=p.owner_id AND n.dedupe_key='equity:'||p.signal_id||':'||v.kind)
            ORDER BY v.at LIMIT 500 ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).update();
        jdbc.sql(INSERT+"""
            SELECT p.user_id,'equity-room:'||p.room_id||':'||p.signal_id||':'||v.kind,'EQUITY_INTRADAY',v.kind,
              CASE v.kind WHEN 'ENTRY' THEN 'Automated equity room entry' ELSE 'Automated equity room exit' END,
              s.trading_symbol||' · '||s.strategy_id||' · Virtual room fill'||
                CASE WHEN v.kind='EXIT' THEN ' · Net P&L ₹'||(f.realized_pnl_delta_paise/100.0)::numeric(20,2)::text ELSE '' END,
              v.at,p.room_id,v.order_id::text,s.trading_symbol,s.strategy_id,v.at
            FROM mind_live_paper_trade p JOIN mind_live_research_signal s ON s.signal_id=p.signal_id
              CROSS JOIN LATERAL (VALUES ('ENTRY',p.entry_at,p.entry_order_id),('EXIT',p.exit_at,p.exit_order_id)) v(kind,at,order_id)
              JOIN customer_paper_manual_order f ON f.id=v.order_id AND f.user_id=p.user_id AND f.room_id=p.room_id
            WHERE v.at>=greatest(now()-interval '48 hours',(SELECT started_at FROM customer_notification_epoch))
              AND NOT EXISTS(SELECT 1 FROM customer_notification n WHERE n.user_id=p.user_id AND n.dedupe_key='equity-room:'||p.room_id||':'||p.signal_id||':'||v.kind)
            ORDER BY v.at LIMIT 500 ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).update();
        jdbc.sql(INSERT+"""
            SELECT b.user_id,'monitor:'||b.id||':'||e.reason||':'||floor(extract(epoch FROM e.evaluated_at)/900)::bigint,CASE r.focus WHEN 'INTRADAY' THEN 'OPTIONS_INTRADAY' ELSE 'OPTIONS_POSITIONAL' END,'SYSTEM',
              'Position monitoring needs attention',
              b.underlying_symbol||' · '||b.strategy_id||' · '||
              CASE WHEN e.reason IN ('BASKET_EXIT_QUOTE_UNAVAILABLE','BASKET_EXIT_QUOTES_STALE') THEN 'Exit quote unavailable. No artificial fill was recorded.'
                   ELSE 'Position management is awaiting verified data or operator review.' END,
              e.evaluated_at,b.room_id,b.id::text,b.underlying_symbol,b.strategy_id,e.evaluated_at
            FROM mind_option_position_event e JOIN mind_option_paper_basket b ON b.id=e.basket_id
              JOIN customer_trading_room r ON r.id=b.room_id AND r.user_id=b.user_id
            WHERE e.evaluated_at>=greatest(now()-interval '48 hours',(SELECT started_at FROM customer_notification_epoch))
              AND e.reason IN ('BASKET_EXIT_QUOTE_UNAVAILABLE','BASKET_EXIT_QUOTES_STALE','BASKET_EXPIRY_SETTLEMENT_REQUIRED','STOCK_OPTION_PHYSICAL_SETTLEMENT_UNSUPPORTED','BASKET_MAINTENANCE_MARGIN_UNAVAILABLE')
              AND NOT EXISTS(SELECT 1 FROM customer_notification n WHERE n.user_id=b.user_id AND n.dedupe_key='monitor:'||b.id||':'||e.reason||':'||floor(extract(epoch FROM e.evaluated_at)/900)::bigint)
            ORDER BY e.evaluated_at LIMIT 500 ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).update();
        if(!ownerSubject.isBlank())opportunities();
        if(calendar.isInsideFnoSession(clock.instant())){stalled();feedHealth();}
        var local=clock.instant().atZone(ZoneId.of("Asia/Kolkata"));
        if(!local.toLocalTime().isBefore(LocalTime.of(15,35)))daily(local.toLocalDate());
    }
    private void opportunities(){
        // Same owner-subject boundary as CustomerMindAnalysisController. Do not distribute
        // global research to other customers; ambiguous identities fail closed.
        jdbc.sql(INSERT+"""
            WITH owner AS (
              SELECT DISTINCT i.user_id FROM app_auth_identity i JOIN app_user u ON u.id=i.user_id
              WHERE i.provider='cognito' AND i.subject=:subject AND u.role='CUSTOMER' AND u.status='ACTIVE'
            ), recent AS (
              SELECT DISTINCT ON(engine,symbol,strategy) engine,symbol,strategy,status,signal,reason,evaluated_at,expires_at
              FROM mind_analysis_observations WHERE evaluated_at>=greatest(now()-interval '15 minutes',(SELECT started_at FROM customer_notification_epoch))
                AND evaluated_at<=now()
              ORDER BY engine,symbol,strategy,evaluated_at DESC
            )
            SELECT o.user_id,'opportunity:'||r.engine||':'||r.symbol||':'||r.strategy||':'||floor(extract(epoch FROM r.evaluated_at)/1800)::bigint,
              r.engine,'OPPORTUNITY','Research opportunity identified',
              r.symbol||' · '||r.strategy||' · '||r.signal||' · Research only; not an order. '||left(r.reason,240),
              r.evaluated_at,NULL,NULL,r.symbol,r.strategy,r.evaluated_at
            FROM recent r CROSS JOIN owner o WHERE (SELECT count(*) FROM owner)=1 AND r.status='RESEARCH_CANDIDATE'
              AND (r.expires_at IS NULL OR r.expires_at>now())
              AND NOT EXISTS(SELECT 1 FROM customer_notification n WHERE n.user_id=o.user_id AND n.dedupe_key=
                'opportunity:'||r.engine||':'||r.symbol||':'||r.strategy||':'||floor(extract(epoch FROM r.evaluated_at)/1800)::bigint)
            ORDER BY r.evaluated_at LIMIT 300 ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).param("subject",ownerSubject).update();
        // Only actual verified regime changes, not a guessed sentiment or unavailable feed.
        jdbc.sql(INSERT+"""
            WITH owner AS (
              SELECT DISTINCT i.user_id FROM app_auth_identity i JOIN app_user u ON u.id=i.user_id
              WHERE i.provider='cognito' AND i.subject=:subject AND u.role='CUSTOMER' AND u.status='ACTIVE'
            ), states AS (
              SELECT DISTINCT symbol,bar_at,split_part(reason,' | ',1) regime FROM mind_engine_observation
              WHERE engine='OPTIONS_INTRADAY' AND bar_at>=now()-interval '20 minutes'
                AND status='RESEARCH_CANDIDATE' AND split_part(reason,' | ',1) IN ('TREND_UP','TREND_DOWN','RANGE','EXPANSION')
            ), changes AS (
              SELECT *,lag(regime) OVER(PARTITION BY symbol ORDER BY bar_at) prior FROM states
            )
            SELECT o.user_id,'regime:'||c.symbol||':'||extract(epoch FROM c.bar_at)::bigint,'OPTIONS_INTRADAY','MARKET','Options market regime changed',
              c.symbol||' · '||replace(c.prior,'_',' ')||' → '||replace(c.regime,'_',' '),c.bar_at,NULL,NULL,c.symbol,NULL,c.bar_at
            FROM changes c CROSS JOIN owner o WHERE (SELECT count(*) FROM owner)=1 AND c.prior<>c.regime
              AND c.bar_at>=greatest(now()-interval '5 minutes',(SELECT started_at FROM customer_notification_epoch))
            ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).param("subject",ownerSubject).update();
    }
    private void feedHealth(){
        if(autoFeed==null||ownerSubject.isBlank())return;
        String state=autoFeed.status().status();
        if(!java.util.Set.of("STALE_SOCKET_BACKOFF","SOURCE_OR_SOCKET_UNAVAILABLE","AUTO_RECONNECTING","BACKOFF").contains(state))return;
        jdbc.sql(INSERT+"""
            WITH owner AS (
              SELECT DISTINCT i.user_id FROM app_auth_identity i JOIN app_user u ON u.id=i.user_id
              WHERE i.provider='cognito' AND i.subject=:subject AND u.role='CUSTOMER' AND u.status='ACTIVE'
            )
            SELECT user_id,'feed:'||floor(extract(epoch FROM now())/900)::bigint,'SYSTEM','SYSTEM','Options market feed interrupted',
              'Automatic quote feed is recovering. Fresh data is required for entries and exits.',now(),NULL,NULL,NULL,NULL,NULL
            FROM owner WHERE (SELECT count(*) FROM owner)=1 ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).param("subject",ownerSubject).update();
    }
    private void stalled(){
        jdbc.sql(INSERT+"""
            SELECT b.user_id,'stalled:'||b.id||':'||floor(extract(epoch FROM now())/900)::bigint,
              CASE r.focus WHEN 'INTRADAY' THEN 'OPTIONS_INTRADAY' ELSE 'OPTIONS_POSITIONAL' END,'SYSTEM',
              'Open position monitoring delayed',b.underlying_symbol||' · No recent worker check. Review connection and automation.',
              now(),b.room_id,b.id::text,b.underlying_symbol,b.strategy_id,NULL
            FROM mind_option_paper_basket b JOIN customer_trading_room r ON r.id=b.room_id AND r.user_id=b.user_id
            WHERE b.closed_at IS NULL AND COALESCE(b.monitor_checked_at,b.created_at)<now()-interval '90 seconds'
            ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).update();
    }
    private void daily(LocalDate day){
        jdbc.sql(INSERT+"""
            WITH results AS (
              SELECT e.user_id,CASE r.focus WHEN 'INTRADAY' THEN 'OPTIONS_INTRADAY' ELSE 'OPTIONS_POSITIONAL' END engine,
                e.realized_pnl_delta_paise/100.0 pnl
              FROM mind_fno_paper_cycle_event e JOIN customer_trading_room r ON r.id=e.room_id AND r.user_id=e.user_id
              WHERE e.status='FILLED_RECONCILED' AND e.action='EXIT' AND e.realized_pnl_delta_paise IS NOT NULL
                AND e.evaluated_at>=(CAST(:day AS date)::timestamp AT TIME ZONE 'Asia/Kolkata')
                AND e.evaluated_at<(CAST(:day AS date)+1)::timestamp AT TIME ZONE 'Asia/Kolkata'
              UNION ALL
              SELECT owner_id,'EQUITY_INTRADAY',net_pnl FROM mind_equity_forward_paper
              WHERE exit_at>=(CAST(:day AS date)::timestamp AT TIME ZONE 'Asia/Kolkata')
                AND exit_at<(CAST(:day AS date)+1)::timestamp AT TIME ZONE 'Asia/Kolkata'
            )
            SELECT user_id,'daily:'||engine||':'||CAST(:day AS text),engine,'DAILY','Daily virtual trading results',
              count(*)||' closed trades · Net P&L ₹'||round(sum(pnl),2)::text,now(),NULL,NULL,NULL,NULL,NULL
            FROM results WHERE (CAST(:day AS date)::timestamp AT TIME ZONE 'Asia/Kolkata')+interval '15 hours 35 minutes'>=(SELECT started_at FROM customer_notification_epoch) GROUP BY user_id,engine ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).param("day",day).update();
    }
}
