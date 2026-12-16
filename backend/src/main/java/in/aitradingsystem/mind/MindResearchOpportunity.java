package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/** MM-05 common envelope for uncalibrated strategy research, not a substitute for
 * RankedOpportunityV2 (which requires independently calibrated model evidence).
 * Product/horizon labels are explicit; no comparison across incompatible horizons
 * or cost methodologies, no account fields and no capital/order authority. */
public record MindResearchOpportunity(
        Product product,Horizon horizon,Direction direction,long instrumentId,String symbol,
        String strategyId,Instant evaluatedAt,Instant validUntil,String regime,
        String methodology,String costCohort,String evidenceRevision,Instant evidenceAvailableAt,
        int developmentRank,int developmentTrades,BigDecimal developmentMeanNetBps,
        int holdoutTrades,BigDecimal holdoutMeanNetBps) {
    public static final String VERSION="mind-research-opportunity.v1";
    public enum Product { EQUITY, ETF, OPTION, FUTURE }
    public enum Horizon { INTRADAY, SWING, POSITIONAL }
    public enum Direction { LONG, SHORT }
    public MindResearchOpportunity {
        Objects.requireNonNull(product);Objects.requireNonNull(horizon);Objects.requireNonNull(direction);
        if(instrumentId<1||symbol==null||symbol.isBlank()||strategyId==null||!strategyId.matches("STR-[0-9]{3}")
                ||evaluatedAt==null||validUntil==null||!validUntil.isAfter(evaluatedAt)
                ||regime==null||regime.isBlank()||methodology==null||methodology.isBlank()
                ||costCohort==null||costCohort.isBlank()
                ||evidenceRevision==null||!evidenceRevision.matches("[a-f0-9]{40}")
                ||evidenceAvailableAt==null||evidenceAvailableAt.isAfter(evaluatedAt)
                ||developmentRank<1||developmentTrades<30||holdoutTrades<10
                ||developmentMeanNetBps==null||developmentMeanNetBps.signum()<=0
                ||holdoutMeanNetBps==null||holdoutMeanNetBps.signum()<=0)
            throw new IllegalArgumentException("Incomplete or nonpositive research evidence");
    }
    public String contractVersion(){return VERSION;}
    public boolean orderDispatchAuthorized(){return false;}
    public boolean canAuthorizeCapital(){return false;}
    /** Historical net outcomes are not expected forward returns. */
    public boolean validAt(Instant cutoff){
        return cutoff!=null&&!cutoff.isBefore(evaluatedAt)&&cutoff.isBefore(validUntil);
    }
}
