package in.aitradingsystem.backtest;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.*;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Session;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Result;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Internal, synchronous research batch over the shared stored market candles.
 * Not an HTTP endpoint, owner-private reader, trading adapter or certification service.
 * Both chronological partitions use the same immutable snapshot, never optimize on test results.
 */
@Service
public final class IntradayResearchBatchBacktestService {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    private static final MathContext MC=MathContext.DECIMAL128;
    public record Request(long instrumentId,LocalDate from,LocalDate to,int developmentSessions,
            BigDecimal feeBpsPerSide,BigDecimal slippageBpsPerSide){}
    public enum Status{COMPLETE_UNCERTIFIED,INVALID_REQUEST,UNSUPPORTED_INSTRUMENT,
        INCOMPLETE_DATA,INVALID_SPLIT,EVALUATOR_ERROR}
    public record Metrics(int trades,int wins,int losses,int flat,BigDecimal winRatePercent,
            BigDecimal grossPnlPerShare,BigDecimal feesPerShare,BigDecimal netPnlPerShare,
            BigDecimal maxRealizedDrawdownPerShare,Optional<BigDecimal> profitFactor){}
    public record Evaluation(String strategyId,Direction direction,Metrics development,Metrics holdout,
            int developmentSignals,int holdoutSignals,
            IntradayReplayDiagnostics.Summary developmentDiagnostics,
            IntradayReplayDiagnostics.Summary holdoutDiagnostics,
            IntradayChronologicalValidation.Report chronologicalValidation){
        public Evaluation(String strategyId,Direction direction,Metrics development,Metrics holdout,
                int developmentSignals,int holdoutSignals,IntradayReplayDiagnostics.Summary developmentDiagnostics,
                IntradayReplayDiagnostics.Summary holdoutDiagnostics){
            this(strategyId,direction,development,holdout,developmentSignals,holdoutSignals,developmentDiagnostics,holdoutDiagnostics,null);
        }
        public Evaluation(String strategyId,Direction direction,Metrics development,Metrics holdout,
                int developmentSignals,int holdoutSignals){
            this(strategyId,direction,development,holdout,developmentSignals,holdoutSignals,null,null,null);
        }
    }
    public record Batch(Status status,String symbol,LocalDate from,LocalDate to,int sessions,
            int developmentSessions,int holdoutSessions,List<Evaluation> evaluations,String reason,
            ShortlistReport shortlist,IntradayRegimeResearchShortlist.Report regimeShortlist){
        public Batch{evaluations=List.copyOf(evaluations);}
        public Batch(Status status,String symbol,LocalDate from,LocalDate to,int sessions,
                int developmentSessions,int holdoutSessions,List<Evaluation> evaluations,String reason,
                ShortlistReport shortlist){
            this(status,symbol,from,to,sessions,developmentSessions,holdoutSessions,evaluations,reason,shortlist,null);
        }
        public Batch(Status status,String symbol,LocalDate from,LocalDate to,int sessions,
                int developmentSessions,int holdoutSessions,List<Evaluation> evaluations,String reason){
            this(status,symbol,from,to,sessions,developmentSessions,holdoutSessions,evaluations,reason,null,null);
        }
    }
    /** Preliminary strategy-direction candidates, not approval or certification. */
    public record ShortlistReport(int limit,int minimumDevelopmentTrades,int minimumHoldoutTrades,
            String rankingBasis,String status,List<IntradayResearchShortlist.Candidate> candidates){
        public ShortlistReport{candidates=List.copyOf(candidates);}
    }
    public static Batch attachPreliminaryShortlist(Batch batch){
        if(batch.status()!=Status.COMPLETE_UNCERTIFIED)return batch;
        int limit=10,developmentTrades=30,holdoutTrades=10;
        var candidates=IntradayResearchShortlist.select(batch,limit,developmentTrades,holdoutTrades);
        return new Batch(batch.status(),batch.symbol(),batch.from(),batch.to(),batch.sessions(),
                batch.developmentSessions(),batch.holdoutSessions(),batch.evaluations(),batch.reason(),
                new ShortlistReport(limit,developmentTrades,holdoutTrades,
                    "DEVELOPMENT_NET_PER_SHARE_DESC_THEN_DRAWDOWN_ASC","PRELIMINARY_UNCERTIFIED",candidates),
                IntradayRegimeResearchShortlist.select(batch,3,developmentTrades,holdoutTrades));
    }
    private final InstrumentMasterService instruments;
    private final MarketDataRepository data;
    private final MarketDataQualityService quality;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final IntradayDirectionalHistoricalReplay replay=new IntradayDirectionalHistoricalReplay();
    private final IntradayDirectionalResearchScanner scanner=new IntradayDirectionalResearchScanner();

    public IntradayResearchBatchBacktestService(InstrumentMasterService instruments,MarketDataRepository data,
            MarketDataQualityService quality,MarketSessionCalendar calendar,Clock clock){
        this.instruments=instruments;this.data=data;this.quality=quality;this.calendar=calendar;this.clock=clock;
    }
    public Batch run(Request r){
        if(r==null||r.instrumentId()<1||r.from()==null||r.to()==null||r.from().isAfter(r.to())
                ||r.to().isAfter(r.from().plusDays(365))
                ||!r.to().isBefore(LocalDate.now(clock.withZone(INDIA)))
                ||!validBps(r.feeBpsPerSide())||!validBps(r.slippageBpsPerSide()))
            return reject(Status.INVALID_REQUEST,"INVALID_OR_UNFINISHED_WINDOW");
        var i=instruments.requireActiveInstrument(r.instrumentId());
        if(!"NSE".equals(i.exchange())||!"NSE_CM".equals(i.exchangeSegment())
                ||i.tradingSymbol()==null||!i.tradingSymbol().endsWith("-EQ"))
            return reject(Status.UNSUPPORTED_INSTRUMENT,"NSE_CASH_EQUITY_REQUIRED");
        var dates=calendar.expectedSessionDates(r.from(),r.to(),INTERVAL);
        // 60 development and 20 holdout sessions are preliminary engineering minima, not certification.
        if(r.developmentSessions()<60||dates.size()-r.developmentSessions()<20)
            return reject(Status.INVALID_SPLIT,"REQUIRE_60_DEVELOPMENT_AND_20_HOLDOUT_SESSIONS");
        var from=r.from().atStartOfDay(INDIA).toInstant();var to=r.to().plusDays(1).atStartOfDay(INDIA).toInstant();
        int expected=dates.size()*75;
        var q=quality.evaluate(i.id(),INTERVAL,from,to);
        if(!quality.eligibleForResearch(q)||q.expectedCandles()!=expected||q.actualCandles()!=expected
                ||q.missingCandles()!=0||q.duplicateCandles()!=0||q.zeroVolumeCandles()!=0)
            return reject(Status.INCOMPLETE_DATA,"QUALITY_OR_COVERAGE_GATE");
        var rows=data.backtestCandles(i.id(),INTERVAL.name(),from,to,expected+1);
        return evaluateSnapshot(r,i,dates,rows,"MARKET_CANDLE");
    }

    /** Package-private reuse for a separately owner-bound, strictly validated private snapshot.
     * No private data is exposed through the existing shared ADMIN controller.
     */
    Batch evaluateSnapshot(Request r,in.aitradingsystem.instrument.Instrument i,List<LocalDate> dates,
            List<MarketCandle> rows,String sourceReference){
        if(r==null||i==null||dates==null||rows==null||r.from()==null||r.to()==null
                ||r.developmentSessions()<60||dates.size()-r.developmentSessions()<20
                ||!validBps(r.feeBpsPerSide())||!validBps(r.slippageBpsPerSide())
                ||!List.of("MARKET_CANDLE","UPSTOX_OWNER_PRIVATE").contains(sourceReference))
            return reject(Status.INVALID_REQUEST,"INVALID_SNAPSHOT_REQUEST");
        boolean privateReliance="UPSTOX_OWNER_PRIVATE".equals(sourceReference)
                &&"RELIANCE-EQ".equals(i.tradingSymbol());
        int expected=privateReliance
                ? dates.stream().mapToInt(RelianceContinuousSession::fiveMinuteBars).sum()
                : dates.size()*75;
        var to=r.to().plusDays(1).atStartOfDay(INDIA).toInstant();
        if(rows.size()!=expected||!CandleSeriesValidator.validate(rows,to,null).valid())
            return reject(Status.INCOMPLETE_DATA,"SNAPSHOT_COUNT_OR_STRUCTURE");
        var sessions=new ArrayList<Session>();
        int offset=0;
        for(var date:dates){
            var slots=privateReliance ? RelianceContinuousSession.expectedSlots(calendar,date)
                    : calendar.expectedSlots(date,INTERVAL);
            int barCount=privateReliance ? RelianceContinuousSession.fiveMinuteBars(date) : 75;
            var open=date.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
            if(slots.size()!=barCount)return reject(Status.INCOMPLETE_DATA,"NON_STANDARD_SESSION");
            var bars=rows.subList(offset,offset+barCount);
            offset+=barCount;
            for(int j=0;j<barCount;j++){
                var c=bars.get(j);var expectedTime=open.plusSeconds(j*300L);
                if(!expectedTime.equals(slots.get(j).timestamp())||!expectedTime.equals(c.candleTime())
                        ||c.instrumentId()!=i.id()||!i.tradingSymbol().equals(c.tradingSymbol())
                        ||!"NSE".equals(c.exchange())||!INTERVAL.name().equals(c.interval())
                        ||!Objects.equals(i.symbolToken(),c.symbolToken())||!Objects.equals(i.catalogueVersion(),c.catalogueVersion())
                        ||c.source()==null||c.source().isBlank()||c.volume()<=0
                        ||("UPSTOX_OWNER_PRIVATE".equals(sourceReference)&&!sourceReference.equals(c.source()))
                        ||c.high().compareTo(c.low())<0||c.open().compareTo(c.low())<0||c.open().compareTo(c.high())>0
                        ||c.close().compareTo(c.low())<0||c.close().compareTo(c.high())>0)
                    return reject(Status.INCOMPLETE_DATA,"SESSION_OR_IDENTITY_MISMATCH");
            }
            sessions.add(new Session(date,bars));
        }
        int split=r.developmentSessions();
        var all=new ArrayList<Evaluation>();
        for(var d:scanner.definitions())for(var direction:Direction.values()){
            if(!d.directions().contains(direction))continue;
            var a=replay.replay(new IntradayDirectionalHistoricalReplay.Request(d.strategyId(),direction,i.id(),i.tradingSymbol(),
                    sourceReference,dates.subList(0,split),sessions.subList(0,split),r.feeBpsPerSide(),r.slippageBpsPerSide()));
            var b=replay.replay(new IntradayDirectionalHistoricalReplay.Request(d.strategyId(),direction,i.id(),i.tradingSymbol(),
                    sourceReference,dates.subList(split,dates.size()),sessions.subList(split,sessions.size()),r.feeBpsPerSide(),r.slippageBpsPerSide()));
            if(a.status()!=IntradayDirectionalHistoricalReplay.Status.COMPLETE||b.status()!=IntradayDirectionalHistoricalReplay.Status.COMPLETE)
                return reject(Status.EVALUATOR_ERROR,"REPLAY_REJECTED_"+d.strategyId()+"_"+direction);
            try {
                all.add(new Evaluation(d.strategyId(),direction,metrics(a),metrics(b),a.signals(),b.signals(),
                        IntradayReplayDiagnostics.summarize(a,sessions.subList(0,split)),
                        IntradayReplayDiagnostics.summarize(b,sessions.subList(split,sessions.size())),
                        IntradayChronologicalValidation.assess(dates,split,a,b)));
            } catch (IllegalArgumentException inconsistentLedger) {
                return reject(Status.EVALUATOR_ERROR,"REPLAY_ACCOUNTING_MISMATCH_"+d.strategyId()+"_"+direction);
            }
        }
        return new Batch(Status.COMPLETE_UNCERTIFIED,i.tradingSymbol(),r.from(),r.to(),dates.size(),split,dates.size()-split,
                all,("UPSTOX_OWNER_PRIVATE".equals(sourceReference)?"OWNER_PRIVATE_PRELIMINARY; ":"")
                        +"PER_SHARE_RESEARCH_ONLY; NO_WALK_FORWARD_OR_CORPORATE_ACTION_ATTESTATION");
    }
    static Metrics metrics(Result result){
        if(result.status()!=IntradayDirectionalHistoricalReplay.Status.COMPLETE)throw new IllegalArgumentException("complete replay required");
        int wins=0,losses=0,flat=0;
        BigDecimal gains=BigDecimal.ZERO,loss=BigDecimal.ZERO,equity=BigDecimal.ZERO,peak=BigDecimal.ZERO,dd=BigDecimal.ZERO;
        BigDecimal gross=BigDecimal.ZERO,fees=BigDecimal.ZERO;
        if(result.signals()<0||result.skippedEntries()<0
                ||(long)result.signals()!=(long)result.trades().size()+result.skippedEntries())
            throw new IllegalArgumentException("replay signal ledger mismatch");
        for(var t:result.trades()){
            if(t.grossPnl()==null||t.fees()==null||t.netPnl()==null||t.fees().signum()<0
                    ||t.grossPnl().subtract(t.fees()).compareTo(t.netPnl())!=0)
                throw new IllegalArgumentException("replay trade ledger mismatch");
            gross=gross.add(t.grossPnl());fees=fees.add(t.fees());
            var n=t.netPnl();
            if(n.signum()>0){wins++;gains=gains.add(n);}else if(n.signum()<0){losses++;loss=loss.subtract(n);}else flat++;
            equity=equity.add(n);peak=peak.max(equity);dd=dd.max(peak.subtract(equity));
        }
        if(result.grossPnl()==null||result.fees()==null||result.netPnl()==null
                ||gross.compareTo(result.grossPnl())!=0||fees.compareTo(result.fees())!=0
                ||equity.compareTo(result.netPnl())!=0)
            throw new IllegalArgumentException("replay aggregate ledger mismatch");
        int count=result.trades().size();
        var rate=count==0?BigDecimal.ZERO:BigDecimal.valueOf(wins).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(count),MC);
        return new Metrics(count,wins,losses,flat,rate,result.grossPnl(),result.fees(),result.netPnl(),dd,
                loss.signum()==0?Optional.empty():Optional.of(gains.divide(loss,MC)));
    }
    private static boolean validBps(BigDecimal x){return x!=null&&x.signum()>=0&&x.compareTo(BigDecimal.valueOf(1000))<=0;}
    private static Batch reject(Status s,String reason){return new Batch(s,null,null,null,0,0,0,List.of(),reason);}
}
