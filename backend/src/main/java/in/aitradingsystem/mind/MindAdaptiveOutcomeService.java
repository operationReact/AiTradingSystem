package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Independent research and private PAPER outcome populations. Neither can
 * substitute for the other. Reads only durable, causally available evidence.
 */
@Service
public class MindAdaptiveOutcomeService {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    public MindAdaptiveOutcomeService(JdbcTemplate jdbc,Clock clock){this.jdbc=jdbc;this.clock=clock;}
    public record ResearchWindow(UUID cohortId,String strategy,String strategyVersion,String protocol,
            String period,long candidates,MindAdaptiveReview.Window outcomes){}
    public record PaperWindow(String strategy,String evaluatorRevision,String provider,String direction,
            long closedTrades,long matchedReceipts,Long feesPaise,Long realizedPnlPaise,BigDecimal meanNetBps){}
    public record Comparison(UUID cohortId,String strategy,String strategyVersion,String protocol,
            MindAdaptiveReview.Review review){}
    public record Report(String contractVersion,Instant asOf,Instant baselineStart,Instant recentStart,
            List<ResearchWindow> marketResearch,List<Comparison> reviews,List<PaperWindow> privatePaper,
            boolean researchTruncated,boolean paperTruncated,List<String> limitations){
        public Report{marketResearch=List.copyOf(marketResearch);reviews=List.copyOf(reviews);
            privatePaper=List.copyOf(privatePaper);limitations=List.copyOf(limitations);}
        public boolean liveMoney(){return false;}
        public boolean promotionAuthorized(){return false;}
        public boolean orderDispatchAuthorized(){return false;}
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
    public Report inspect(UUID owner){
        if(owner==null)throw new IllegalArgumentException("Owner required");
        Instant now=clock.instant(),recent=now.minusSeconds(30L*86400),baseline=now.minusSeconds(60L*86400);
        Timestamp at=Timestamp.from(now),split=Timestamp.from(recent),start=Timestamp.from(baseline);
        // Candidate coverage is retained even when a candidate has no outcome.
        // Only recorded outcomes with matching immutable fingerprints are counted.
        var research=jdbc.query("""
            SELECT c.id,r.strategy_code,r.strategy_version,c.protocol_version,
                CASE WHEN r.signal_candle_at>=? THEN 'RECENT' ELSE 'BASELINE' END AS period,
                count(*),count(o.cohort_id),
                count(o.cohort_id) FILTER(WHERE o.illustrative_net_return_percent>0),
                avg(o.illustrative_net_return_percent*100)
            FROM mind_prospective_signal_receipt r
            JOIN mind_prospective_cohort c ON c.id=r.cohort_id
            LEFT JOIN mind_prospective_outcome o ON o.cohort_id=r.cohort_id AND o.member_slot=r.member_slot
                AND o.signal_candle_at=r.signal_candle_at AND o.candidate_fingerprint=r.candidate_fingerprint
                AND o.signal_source_digest=r.source_digest AND o.evaluated_at<=?
            WHERE r.status='RESEARCH_CANDIDATE' AND r.signal_candle_at>=? AND r.recorded_at<=?
            GROUP BY c.id,r.strategy_code,r.strategy_version,c.protocol_version,period
            ORDER BY c.id,r.strategy_code,r.strategy_version,c.protocol_version,period LIMIT 201
            """,(rs,n)->new ResearchWindow(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
                rs.getString(4),rs.getString(5),rs.getLong(6),
                new MindAdaptiveReview.Window(rs.getLong(7),rs.getLong(8),rs.getBigDecimal(9))),
                split,at,start,at);
        // No join with prospective market outcomes: the simulator ledger has its
        // own costs and selection effects. Restrict all receipts to the exact owner/room.
        var paper=jdbc.query("""
            SELECT s.strategy_id,s.evaluator_revision,s.data_provider,s.direction,count(*),
                count(*) FILTER(WHERE b.id IS NOT NULL AND e.id IS NOT NULL),
                sum(b.fees_paise+e.fees_paise) FILTER(WHERE b.id IS NOT NULL AND e.id IS NOT NULL),
                sum(e.realized_pnl_delta_paise) FILTER(WHERE b.id IS NOT NULL AND e.id IS NOT NULL),
                avg(e.realized_pnl_delta_paise::numeric*10000/NULLIF(b.notional_paise+b.fees_paise,0))
                    FILTER(WHERE b.id IS NOT NULL AND e.id IS NOT NULL)
            FROM mind_live_paper_trade t JOIN mind_live_research_signal s ON s.signal_id=t.signal_id
            JOIN customer_trading_room r ON r.id=t.room_id AND r.user_id=t.user_id AND r.mode='PAPER'
            LEFT JOIN customer_paper_manual_order b ON b.id=t.entry_order_id AND b.user_id=t.user_id
                AND b.room_id=t.room_id AND b.instrument_id=t.instrument_id AND b.side='BUY' AND b.quantity=t.quantity
            LEFT JOIN customer_paper_manual_order e ON e.id=t.exit_order_id AND e.user_id=t.user_id
                AND e.room_id=t.room_id AND e.instrument_id=t.instrument_id AND e.side='SELL' AND e.quantity=t.quantity
            WHERE t.user_id=? AND t.exit_at>=? AND t.exit_at<=? AND t.exit_order_id IS NOT NULL
              AND s.evaluated_at<=t.entry_at
            GROUP BY s.strategy_id,s.evaluator_revision,s.data_provider,s.direction
            ORDER BY s.strategy_id,s.evaluator_revision,s.data_provider,s.direction LIMIT 101
            """,(rs,n)->{
                long total=rs.getLong(5),matched=rs.getLong(6);
                return new PaperWindow(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                    total,matched,matched==total?exactPaise(rs.getBigDecimal(7)):null,
                    matched==total?exactPaise(rs.getBigDecimal(8)):null,matched==total?rs.getBigDecimal(9):null);
            },owner,split,at);
        boolean rt=research.size()>200,pt=paper.size()>100;
        var bounded=List.copyOf(research.subList(0,Math.min(200,research.size())));
        return new Report("mind.adaptive-outcomes.v1",now,baseline,recent,bounded,
            rt?List.of():comparisons(bounded),List.copyOf(paper.subList(0,Math.min(100,paper.size()))),rt,pt,
            List.of("Market research uses illustrative 10 bps fees and 5 bps slippage per side.",
                "PAPER returns use recorded simulator fees, not real broker charges.",
                "Only same-cohort/version/protocol research windows are compared; no expected-return calibration.",
                "Regime attribution, model drift, causal significance and champion/challenger promotion are not certified."));
    }
    static Long exactPaise(BigDecimal value){
        return value==null?null:value.longValueExact();
    }
    static List<Comparison> comparisons(List<ResearchWindow> windows){
        record Key(UUID cohort,String strategy,String version,String protocol){}
        var groups=new java.util.LinkedHashMap<Key,java.util.Map<String,ResearchWindow>>();
        for(var w:windows){
            var g=groups.computeIfAbsent(new Key(w.cohortId(),w.strategy(),w.strategyVersion(),w.protocol()),
                    k->new java.util.HashMap<>());
            if(g.putIfAbsent(w.period(),w)!=null)throw new IllegalArgumentException("Duplicate outcome window");
        }
        return groups.entrySet().stream().map(e->{
            var b=e.getValue().get("BASELINE");var r=e.getValue().get("RECENT");
            MindAdaptiveReview.Review review;
            // Unresolved candidate outcomes cannot establish a comparable cohort.
            if(b==null||r==null||b.candidates()!=b.outcomes().observations()||r.candidates()!=r.outcomes().observations())
                review=new MindAdaptiveReview.Review("INSUFFICIENT_EVIDENCE",null,List.of("OUTCOME_COVERAGE_INCOMPLETE"));
            else review=MindAdaptiveReview.compare(b.outcomes(),r.outcomes());
            var k=e.getKey();return new Comparison(k.cohort(),k.strategy(),k.version(),k.protocol(),review);
        }).toList();
    }
}
