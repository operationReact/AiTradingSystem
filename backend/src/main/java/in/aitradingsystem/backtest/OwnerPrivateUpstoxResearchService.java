package in.aitradingsystem.backtest;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.*;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Internal personal-only replay; never reads another owner or shared candles. */
@Service
public class OwnerPrivateUpstoxResearchService {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private final JdbcTemplate jdbc;
    private final InstrumentMasterService instruments;
    private final MarketSessionCalendar calendar;
    private final UpstoxNseEquityIsinSource identities;
    private final IntradayResearchBatchBacktestService replay;
    private final Clock clock;
    private final String owner;
    public OwnerPrivateUpstoxResearchService(JdbcTemplate jdbc,InstrumentMasterService instruments,
            MarketSessionCalendar calendar,UpstoxNseEquityIsinSource identities,
            IntradayResearchBatchBacktestService replay,Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String owner){
        this.jdbc=jdbc;this.instruments=instruments;this.calendar=calendar;
        this.identities=identities;this.replay=replay;this.clock=clock;this.owner=owner;
    }
    public boolean authorizes(String subject){return owner!=null&&!owner.isBlank()&&owner.equals(subject);}
    public IntradayResearchBatchBacktestService.Batch run(String subject,
            IntradayResearchBatchBacktestService.Request r){
        if(!authorizes(subject))throw new SecurityException("Owner authorization required");
        if(r==null||r.instrumentId()<1||r.from()==null||r.to()==null||r.from().isAfter(r.to())
                ||ChronoUnit.DAYS.between(r.from(),r.to())>150
                ||!r.to().isBefore(LocalDate.now(clock.withZone(INDIA))))
            return rejected("INVALID_PRIVATE_WINDOW");
        var instrument=instruments.requireActiveInstrument(r.instrumentId());
        if(!"NSE".equals(instrument.exchange())||!"NSE_CM".equals(instrument.exchangeSegment())
                ||!"RELIANCE-EQ".equals(instrument.tradingSymbol()))return rejected("UNSUPPORTED_PRIVATE_INSTRUMENT");
        var isin=identities.resolve("NSE",instrument.tradingSymbol()).orElse(null);
        if(isin==null)return rejected("PRIVATE_ISIN_UNAVAILABLE");
        var dates=calendar.expectedSessionDates(r.from(),r.to(),HistoricalCandleInterval.FIVE_MINUTE);
        if(dates.size()!=80||r.developmentSessions()!=60)return rejected("REQUIRE_EXACT_60_20_SPLIT");
        var rows=jdbc.query("""
            SELECT candle_time,open_price,high_price,low_price,close_price,volume,source,fetched_at
            FROM owner_private_upstox_intraday_candle
            WHERE owner_subject=? AND isin=? AND trading_symbol=? AND session_date BETWEEN ? AND ?
            ORDER BY candle_time LIMIT 6001
            """,(rs,n)->new MarketCandle(0,instrument.id(),"NSE",instrument.tradingSymbol(),
                instrument.symbolToken(),instrument.catalogueVersion(),"FIVE_MINUTE",
                rs.getTimestamp("candle_time").toInstant(),rs.getBigDecimal("open_price"),
                rs.getBigDecimal("high_price"),rs.getBigDecimal("low_price"),
                rs.getBigDecimal("close_price"),rs.getLong("volume"),rs.getString("source"),
                rs.getTimestamp("fetched_at").toInstant()),owner,isin,instrument.tradingSymbol(),r.from(),r.to());
        if(!identities.resolve("NSE",instrument.tradingSymbol()).filter(isin::equals).isPresent()
                ||!instrument.equals(instruments.requireActiveInstrument(r.instrumentId())))
            return rejected("PRIVATE_IDENTITY_CHANGED");
        return IntradayResearchBatchBacktestService.attachPreliminaryShortlist(
                replay.evaluateSnapshot(r,instrument,dates,rows,"UPSTOX_OWNER_PRIVATE"));
    }
    private static IntradayResearchBatchBacktestService.Batch rejected(String reason){
        return new IntradayResearchBatchBacktestService.Batch(
                IntradayResearchBatchBacktestService.Status.INCOMPLETE_DATA,null,null,null,
                0,0,0,List.of(),reason);
    }
}
