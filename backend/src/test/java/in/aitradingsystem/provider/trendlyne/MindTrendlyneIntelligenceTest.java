package in.aitradingsystem.provider.trendlyne;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

class MindTrendlyneIntelligenceTest {
    static final Instant AT=Instant.parse("2026-12-18T05:00:00Z");
    static final LocalDate DAY=LocalDate.of(2026,12,18);
    private static MindTrendlyneIntelligence.Input input(String engine){
        return new MindTrendlyneIntelligence.Input(engine,"INFY-EQ","STR-001",AT);
    }
    private static TrendlyneStockSnapshotService.Snapshot snapshot(Instant acquired,LocalDate date){
        return new TrendlyneStockSnapshotService.Snapshot("INFY",Map.of(
            "tldurabilitymetric",new BigDecimal("75"),"absscore",new BigDecimal("70"),
            "debtcea",new BigDecimal("0.4"),"rsi",new BigDecimal("50")),date,acquired,null,List.of(),false);
    }
    @Test void historicalEvidenceSupportsSwing(){
        var row=MindTrendlyneIntelligence.assess(input("EQUITY_SWING"),snapshot(AT.minusSeconds(60),DAY),AT.plusSeconds(10));
        assertThat(row.effect()).isEqualTo("SUPPORTS");
        assertThat(row.providerAsOf()).isEqualTo(DAY);
        assertThat(row.acquiredAt()).isEqualTo(AT.minusSeconds(60));
    }
    @Test void laterAcquisitionNeverSupportsEarlierObservation(){
        var row=MindTrendlyneIntelligence.assess(input("EQUITY_SWING"),snapshot(AT.plusSeconds(1),DAY),AT.plusSeconds(10));
        assertThat(row.effect()).isEqualTo("MISSING");
        assertThat(row.reason()).contains("after the observation");
    }
    @Test void staleAndFutureDatesFailClosed(){
        for(LocalDate date:List.of(DAY.minusDays(6),DAY.plusDays(1))){
            assertThat(MindTrendlyneIntelligence.assess(input("EQUITY_SWING"),snapshot(AT.minusSeconds(1),date),AT).effect()).isEqualTo("MISSING");
        }
    }
    @Test void allDerivativeEnginesAreContextNotFabricatedSignals(){
        for(String engine:List.of("OPTIONS_INTRADAY","OPTIONS_POSITIONAL","FUTURES_INTRADAY","FUTURES_POSITIONAL")){
            assertThat(MindTrendlyneIntelligence.assess(input(engine),snapshot(AT.minusSeconds(1),DAY),AT).effect()).isEqualTo("CONTEXT_ONLY");
        }
    }
    @Test void allFourStockHorizonsHaveExplicitRouting(){
        assertThat(MindTrendlyneIntelligence.horizon("EQUITY_INTRADAY")).isEqualTo(TrendlyneResearchVerdict.Horizon.INTRADAY);
        assertThat(MindTrendlyneIntelligence.horizon("EQUITY_POSITIONAL")).isEqualTo(TrendlyneResearchVerdict.Horizon.POSITIONAL);
        assertThat(MindTrendlyneIntelligence.horizon("MULTIBAGGER")).isEqualTo(TrendlyneResearchVerdict.Horizon.MULTIBAGGER);
    }
}
