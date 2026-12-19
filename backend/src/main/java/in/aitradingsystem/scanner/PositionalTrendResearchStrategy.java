package in.aitradingsystem.scanner;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Completed daily 50/200-session trend observation. Experimental research, not an order rule. */
@Component
public final class PositionalTrendResearchStrategy implements ScannerStrategy {
    public static final String NAME="POSITIONAL_TREND_50_200_V1";
    @Override public String name(){return NAME;}
    @Override public int minimumCandles(){return 201;}
    @Override public StrategyDescriptor descriptor(){
        return new StrategyDescriptor(NAME,"1","Positional 50/200 day trend",SwingSupport.DAILY_ONLY,
            minimumCandles(),TradingStyle.POSITIONAL,false,"HEALTHY",true,false);
    }
    @Override public Optional<ScanCandidate> evaluate(ScanContext context){
        if(SwingSupport.notDaily(context)||context.candles().size()<minimumCandles())return Optional.empty();
        var bars=context.candles();int end=bars.size();
        var close=bars.getLast().close();
        var fast=average(bars,end,50);var slow=average(bars,end,200);
        var previousSlow=average(bars,end-1,200);
        if(close.compareTo(fast)<=0||fast.compareTo(slow)<=0||slow.compareTo(previousSlow)<=0)return Optional.empty();
        var stop=IndicatorMath.lowestLow(bars,end-20,end);
        return SwingSupport.longCandidate(context,NAME,0.60,close,stop,
            SwingSupport.rewardTarget(close,stop,new BigDecimal("2")),bars.getLast().candleTime(),
            List.of("CLOSE_ABOVE_SMA50","SMA50_ABOVE_SMA200","SMA200_RISING","POSITIONAL_TREND_RESEARCH"));
    }
    private static BigDecimal average(List<in.aitradingsystem.marketdata.MarketCandle> bars,int end,int count){
        return bars.subList(end-count,end).stream().map(in.aitradingsystem.marketdata.MarketCandle::close)
            .reduce(BigDecimal.ZERO,BigDecimal::add).divide(BigDecimal.valueOf(count),java.math.MathContext.DECIMAL64);
    }
}
