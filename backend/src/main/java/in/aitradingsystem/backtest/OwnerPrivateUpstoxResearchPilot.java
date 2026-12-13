package in.aitradingsystem.backtest;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.marketdata.RelianceContinuousSession;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Single-host PAPER, one frozen preliminary batch; no orders or eligibility updates. */
@Component
@ConditionalOnProperty(name="MINTTICK_UPSTOX_OWNER_PRIVATE_INTRADAY_ENABLED",havingValue="true")
public class OwnerPrivateUpstoxResearchPilot {
    private static final String POLICY="private-preliminary-v2-nse-cts-5bps-5bps";
    private static final String SYMBOL="RELIANCE-EQ";
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private final JdbcTemplate jdbc;
    private final InstrumentMasterService instruments;
    private final MarketSessionCalendar calendar;
    private final UpstoxNseEquityIsinSource identities;
    private final OwnerPrivateUpstoxResearchService research;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final String owner,mode,from,through;
    public OwnerPrivateUpstoxResearchPilot(JdbcTemplate jdbc,InstrumentMasterService instruments,
            MarketSessionCalendar calendar,UpstoxNseEquityIsinSource identities,
            OwnerPrivateUpstoxResearchService research,ObjectMapper mapper,Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String owner,
            @Value("${TRADING_MODE:}") String mode,
            @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_FROM:}") String from,
            @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_THROUGH:}") String through){
        this.jdbc=jdbc;this.instruments=instruments;this.calendar=calendar;this.identities=identities;
        this.research=research;this.mapper=mapper;this.clock=clock;this.owner=owner;this.mode=mode;
        this.from=from;this.through=through;
    }
    @Scheduled(initialDelay=120000,fixedDelay=120000)
    public synchronized void tick(){
        if(!"PAPER".equals(mode)||!research.authorizes(owner))return;
        LocalDate start,limit;
        try{start=LocalDate.parse(from);limit=LocalDate.parse(through);}
        catch(RuntimeException invalid){return;}
        if(start.isAfter(limit)||ChronoUnit.DAYS.between(start,limit)>150
                ||!limit.isBefore(LocalDate.now(clock.withZone(INDIA))))return;
        var dates=calendar.expectedSessionDates(start,limit,HistoricalCandleInterval.FIVE_MINUTE);
        if(dates.size()<80)return;
        LocalDate end=dates.get(79);
        var cohort=dates.subList(0,80);
        int expected=0;
        for(var date:cohort){
            var slots=RelianceContinuousSession.expectedSlots(calendar,date);
            if(slots.isEmpty())return;
            expected+=slots.size();
        }
        var instrument=instruments.activeInstrumentBySymbol("NSE",SYMBOL).orElse(null);
        var isin=identities.resolve("NSE",SYMBOL).orElse(null);
        if(instrument==null||isin==null)return;
        Long count=jdbc.queryForObject("""
            SELECT count(*) FROM owner_private_upstox_intraday_candle
            WHERE owner_subject=? AND isin=? AND trading_symbol=? AND session_date BETWEEN ? AND ?
            """,Long.class,owner,isin,SYMBOL,start,end);
        if(count==null||count!=expected)return;
        var at=clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
        boolean claimed=jdbc.query("""
            INSERT INTO owner_private_upstox_intraday_research
            (owner_subject,isin,date_from,date_through,policy_version,attempted_at,status)
            VALUES (?,?,?,?,?,?,'RUNNING')
            ON CONFLICT(owner_subject,isin,date_from,date_through,policy_version) DO UPDATE
            SET attempted_at=EXCLUDED.attempted_at,status='RUNNING',completed_at=NULL
            WHERE owner_private_upstox_intraday_research.status<>'COMPLETE_UNCERTIFIED'
              AND owner_private_upstox_intraday_research.attempted_at<?
            RETURNING isin
            """,(rs,n)->rs.getString(1),owner,isin,start,end,POLICY,at,at.minusHours(12)).size()==1;
        if(!claimed)return;
        try{
            // Fixed hypothetical costs, not a claim of actual broker charges.
            var result=research.run(owner,new IntradayResearchBatchBacktestService.Request(
                    instrument.id(),start,end,60,BigDecimal.valueOf(5),BigDecimal.valueOf(5)));
            if(result.status()!=IntradayResearchBatchBacktestService.Status.COMPLETE_UNCERTIFIED)
                throw new IllegalStateException("Private replay rejected");
            int strategies=(int)result.evaluations().stream().map(e->e.strategyId()).distinct().count();
            int changed=jdbc.update("""
                UPDATE owner_private_upstox_intraday_research
                SET status='COMPLETE_UNCERTIFIED',completed_at=now(),evaluation_count=?,strategy_count=?,
                    result_json=CAST(? AS jsonb)
                WHERE owner_subject=? AND isin=? AND date_from=? AND date_through=? AND policy_version=?
                  AND attempted_at=? AND status='RUNNING'
                """,result.evaluations().size(),strategies,mapper.writeValueAsString(result),
                    owner,isin,start,end,POLICY,at);
            if(changed!=1)throw new IllegalStateException("Private replay claim expired");
        }catch(Exception failure){
            jdbc.update("""
                UPDATE owner_private_upstox_intraday_research SET status='FAILED',completed_at=now()
                WHERE owner_subject=? AND isin=? AND date_from=? AND date_through=? AND policy_version=?
                  AND attempted_at=? AND status='RUNNING'
                """,owner,isin,start,end,POLICY,at);
        }
    }
}
