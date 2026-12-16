package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.risk.RiskPolicyConfigRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Owner-wide PAPER evidence only. Derivatives, stale marks and unclassified
 * sectors are explicit gaps, not zero exposures. No broker funds are pooled.
 */
@Service
public class MindOwnerCapitalRiskService {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final int MAX_POSITIONS=1000;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final RiskPolicyConfigRepository policies;
    private final MarketLastTickStore ticks;
    private final Clock clock;
    public MindOwnerCapitalRiskService(JdbcTemplate jdbc,RiskPolicyConfigRepository policies,
            MarketLastTickStore ticks,Clock clock){
        this.jdbc=jdbc;this.named=new NamedParameterJdbcTemplate(jdbc);
        this.policies=policies;this.ticks=ticks;this.clock=clock;
    }
    public record Approval(UUID policyId,int policyVersion,long maxAccountGrossPaise,
            BigDecimal maxSectorPercent,Instant approvedAt){}
    public record ApprovalRequest(UUID policyId,int policyVersion,long maxAccountGrossPaise,
            BigDecimal maxSectorPercent,String confirmation){}
    public record Report(Instant asOf,UUID policyId,int policyVersion,Approval approval,
            int wallets,int openEquitySymbols,long openOptionPositions,
            long reservedPaise,BigDecimal markedGrossInr,
            Map<String,BigDecimal> sectorExposureInr,String candidateSector,List<String> blockers){
        public Report {sectorExposureInr=Map.copyOf(sectorExposureInr);blockers=List.copyOf(blockers);}
        public boolean orderDispatchAuthorized(){return false;}
    }
    record Wallet(UUID room,boolean halted,long reserved,long initial){}
    record Holding(long id,long quantity,BigDecimal costInr){}
    @Transactional
    public Approval approve(UUID owner,ApprovalRequest request){
        Objects.requireNonNull(owner);Objects.requireNonNull(request);
        var active=policies.requireActive();
        if(!"APPROVE EXACT PAPER CAPITAL POLICY".equals(request.confirmation())
                ||!active.id().equals(request.policyId())||active.version()!=request.policyVersion()
                ||request.maxAccountGrossPaise()<=0||request.maxAccountGrossPaise()>100000000000L
                ||request.maxSectorPercent()==null||request.maxSectorPercent().signum()<=0
                ||request.maxSectorPercent().compareTo(BigDecimal.valueOf(100))>0
                ||request.maxSectorPercent().scale()>4)
            throw new IllegalArgumentException("Explicit current PAPER policy and bounded limits required");
        jdbc.update("""
            INSERT INTO mind_owner_paper_capital_policy(owner_id,risk_policy_id,risk_policy_version,
                max_account_gross_paise,max_sector_percent,approved_at)
            VALUES (?,?,?,?,?,clock_timestamp())
            ON CONFLICT(owner_id) DO UPDATE SET risk_policy_id=EXCLUDED.risk_policy_id,
                risk_policy_version=EXCLUDED.risk_policy_version,max_account_gross_paise=EXCLUDED.max_account_gross_paise,
                max_sector_percent=EXCLUDED.max_sector_percent,approved_at=EXCLUDED.approved_at,revoked_at=NULL
            """,owner,active.id(),active.version(),request.maxAccountGrossPaise(),request.maxSectorPercent());
        return approval(owner);
    }
    @Transactional
    public void revoke(UUID owner){
        Objects.requireNonNull(owner);
        jdbc.update("UPDATE mind_owner_paper_capital_policy SET revoked_at=clock_timestamp() WHERE owner_id=? AND revoked_at IS NULL",owner);
    }
    private Approval approval(UUID owner){return approval(owner,false);}
    private Approval approval(UUID owner,boolean lock){
        return jdbc.query("""
            SELECT risk_policy_id,risk_policy_version,max_account_gross_paise,max_sector_percent,approved_at
            FROM mind_owner_paper_capital_policy WHERE owner_id=? AND revoked_at IS NULL
            """+(lock?" FOR SHARE":""),(rs,n)->new Approval(rs.getObject(1,UUID.class),rs.getInt(2),rs.getLong(3),
                    rs.getBigDecimal(4),rs.getTimestamp(5).toInstant()),owner).stream().findFirst().orElse(null);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
    public Report inspect(UUID owner){return collect(owner,null,null,false);}
    /** Existing configured single-room bridge already owns its wallet lock.
     * Lock all existing PAPER wallets during the entry decision. Other unpaused
     * rooms are blocked, rather than treating concurrent account-wide allocation
     * as certified. No new order capability is introduced.
     */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean entryAllowed(UUID owner,UUID room,long instrument,long debitPaise,int expectedPolicyVersion){
        Report report=collect(owner,room,instrument,true);
        return report.policyVersion()==expectedPolicyVersion&&withinLimits(report,debitPaise);
    }
    private Report collect(UUID owner,UUID room,Long candidate,boolean lock){
        Objects.requireNonNull(owner);
        var p=policies.requireActive();
        var a=approval(owner,lock);
        Instant now=clock.instant();
        var blockers=new ArrayList<String>();
        if(lock&&!jdbc.query("""
            SELECT id FROM risk_policy_config WHERE id=? AND active=TRUE
              AND effective_from<=statement_timestamp()
              AND (effective_to IS NULL OR effective_to>statement_timestamp()) FOR SHARE
            """,(rs,n)->rs.getObject(1,UUID.class),p.id()).equals(List.of(p.id())))
            blockers.add("ACTIVE_POLICY_CHANGED");
        if(a==null||!p.id().equals(a.policyId())||p.version()!=a.policyVersion()||a.approvedAt().isAfter(now))
            blockers.add("OWNER_POLICY_APPROVAL_REQUIRED");
        var wallets=jdbc.query("""
            SELECT w.room_id,w.halted,w.reserved_cash_paise,w.initial_cash_paise
            FROM customer_paper_account w JOIN customer_trading_room r ON r.id=w.room_id AND r.user_id=w.user_id
            WHERE w.user_id=? AND r.mode='PAPER' AND r.status='PAPER_FUNDED'
            ORDER BY w.room_id LIMIT 101
            """+(lock?" FOR UPDATE OF w":""),(rs,n)->new Wallet(rs.getObject(1,UUID.class),rs.getBoolean(2),rs.getLong(3),rs.getLong(4)),owner);
        if(wallets.size()>100)blockers.add("WALLET_COVERAGE_LIMIT");
        if(room!=null){
            if(wallets.stream().noneMatch(w->w.room().equals(room)&&!w.halted()))blockers.add("TARGET_WALLET_UNAVAILABLE");
            if(wallets.stream().anyMatch(w->!w.room().equals(room)&&!w.halted()))blockers.add("MULTIPLE_ACTIVE_PAPER_WALLETS");
        }
        long reserved=0,initial=0;
        for(var w:wallets){reserved=Math.addExact(reserved,w.reserved());initial=Math.addExact(initial,w.initial());}
        if(a!=null){
            var date=now.atZone(IST).toLocalDate();
            var start=java.sql.Timestamp.from(date.atStartOfDay(IST).toInstant());
            var end=java.sql.Timestamp.from(date.plusDays(1).atStartOfDay(IST).toInstant());
            var day=jdbc.queryForObject("""
                SELECT COALESCE(SUM(pnl),0)::bigint,COUNT(*) FROM (
                    SELECT realized_pnl_delta_paise AS pnl FROM customer_paper_manual_order
                    WHERE user_id=? AND created_at>=? AND created_at<?
                    UNION ALL
                    SELECT realized_pnl_delta_paise AS pnl FROM customer_paper_fno_order
                    WHERE user_id=? AND created_at>=? AND created_at<?
                ) f
                """,(rs,n)->new MindPaperAllocationPreviewService.DayRisk(rs.getLong(1),rs.getLong(2)),
                owner,start,end,owner,start,end);
            blockers.addAll(MindPaperAllocationPreviewService.entryRiskBlockers(
                    Math.min(initial,a.maxAccountGrossPaise()),day,p));
        }
        if(reserved!=0)blockers.add("OUTSTANDING_ACCOUNT_RESERVATIONS");
        Long options=jdbc.queryForObject("""
            SELECT COUNT(*) FROM customer_paper_fno_position p JOIN customer_paper_account w
              ON w.room_id=p.room_id AND w.user_id=p.user_id
            WHERE p.user_id=? AND p.quantity>0
            """,Long.class,owner);
        if(options==null||options>0)blockers.add("DERIVATIVE_RISK_NOT_VERIFIED");
        var holdings=jdbc.query("""
            SELECT p.instrument_id,SUM(p.quantity)::bigint,
                   SUM(p.avg_cost_paise::numeric*p.quantity)/100
            FROM customer_paper_manual_position p JOIN customer_paper_account w
              ON w.room_id=p.room_id AND w.user_id=p.user_id
            WHERE p.user_id=? AND p.quantity>0 GROUP BY p.instrument_id
            ORDER BY p.instrument_id LIMIT 1001
            """,(rs,n)->new Holding(rs.getLong(1),rs.getLong(2),rs.getBigDecimal(3)),owner);
        if(holdings.size()>MAX_POSITIONS)blockers.add("POSITION_COVERAGE_LIMIT");
        if(holdings.size()>=p.maxOpenPositions())blockers.add("ACCOUNT_POSITION_LIMIT");
        if(candidate!=null&&holdings.stream().anyMatch(h->h.id()==candidate))
            blockers.add("ACCOUNT_SYMBOL_ALREADY_HELD");
        var ids=new TreeSet<Long>();
        holdings.forEach(h->ids.add(h.id()));
        if(candidate!=null)ids.add(candidate);
        var sectors=new HashMap<Long,String>();
        if(!ids.isEmpty()){
            LocalDate date=now.atZone(IST).toLocalDate();
            named.query("""
                SELECT i.instrument_id,min(upper(trim(m.sector))) AS sector
                FROM instrument_master i JOIN instrument_catalogue_state s
                  ON s.singleton_id=1 AND s.active_version=i.catalogue_version
                JOIN market_universe_member m ON m.trading_symbol=i.trading_symbol
                WHERE i.instrument_id IN (:ids) AND i.active AND i.exchange='NSE'
                  AND m.sector IS NOT NULL AND trim(m.sector)<>'' AND m.source IS NOT NULL
                  AND trim(m.source)<>'' AND m.as_of BETWEEN :oldest AND :date
                GROUP BY i.instrument_id HAVING count(DISTINCT upper(trim(m.sector)))=1
                """,Map.of("ids",ids,"oldest",date.minusDays(90),"date",date),
                rs->{sectors.put(rs.getLong(1),rs.getString(2));});
        }
        var prices=ticks.lastFor(holdings.stream().map(Holding::id).toList());
        var exposure=new TreeMap<String,BigDecimal>();
        BigDecimal gross=BigDecimal.ZERO;
        boolean complete=holdings.size()<=MAX_POSITIONS;
        for(var h:holdings){
            String sector=sectors.get(h.id());
            var t=prices.get(h.id());
            if(sector==null){blockers.add("SECTOR_UNVERIFIED:"+h.id());complete=false;}
            if(t==null||t.ltp()==null||t.ltp().signum()<=0||t.exchangeAt()==null
                    ||t.exchangeAt().isAfter(now)||t.exchangeAt().isBefore(now.minusSeconds(Math.min(15,p.marketStateMaxAgeSeconds())))){
                blockers.add("MARK_UNAVAILABLE:"+h.id());complete=false;continue;
            }
            BigDecimal value=t.ltp().multiply(BigDecimal.valueOf(h.quantity())).max(h.costInr());
            gross=gross.add(value);
            if(sector!=null)exposure.merge(sector,value,BigDecimal::add);
        }
        String candidateSector=candidate==null?null:sectors.get(candidate);
        if(candidate!=null&&candidateSector==null)blockers.add("CANDIDATE_SECTOR_UNVERIFIED");
        return new Report(now,p.id(),p.version(),a,wallets.size(),holdings.size(),
                options==null?-1:options,reserved,complete?gross:null,complete?exposure:Map.of(),candidateSector,blockers);
    }
    static boolean withinLimits(Report r,long debitPaise){
        if(r==null||debitPaise<=0||!r.blockers().isEmpty()||r.approval()==null
                ||r.markedGrossInr()==null||r.candidateSector()==null)return false;
        var cap=BigDecimal.valueOf(r.approval().maxAccountGrossPaise(),2);
        var debit=BigDecimal.valueOf(debitPaise,2);
        var sectorCap=cap.multiply(r.approval().maxSectorPercent()).divide(BigDecimal.valueOf(100));
        return r.markedGrossInr().add(debit).compareTo(cap)<=0
                &&r.sectorExposureInr().getOrDefault(r.candidateSector(),BigDecimal.ZERO).add(debit).compareTo(sectorCap)<=0;
    }
}
