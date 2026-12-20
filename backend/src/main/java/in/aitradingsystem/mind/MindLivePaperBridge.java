package in.aitradingsystem.mind;

import in.aitradingsystem.certification.IntradayStrategyEligibilityService;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.tradingrooms.CustomerPaperOrderService;
import in.aitradingsystem.tradingrooms.MindPaperEntryCapitalService;
import in.aitradingsystem.risk.PositionSizeRequest;
import in.aitradingsystem.risk.TradingStyle;
import org.springframework.beans.factory.annotation.Autowired;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Opt-in, cash-equity, long-only virtual execution. Never imports a broker order client. */
@Service
public class MindLivePaperBridge {
    static final String CONTRACT="MIND_LONG_PAPER_V1";
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private static final BigDecimal MAX_DIVERGENCE=new BigDecimal("0.03");
    private final JdbcTemplate jdbc;
    private final CustomerPaperOrderService orders;
    private final InstrumentMasterService instruments;
    private final MarketLastTickStore ticks;
    private final MarketSessionCalendar calendar;
    private final GoldenSourceRightsRepository rights;
    private final IntradayStrategyEligibilityService eligibility;
    private final MindBrokerPreferenceService preferences;
    private final Clock clock;
    private final boolean enabled;
    private final String ownerSubject;
    private final UUID owner,room;
    private final MindPaperEntryCapitalService capital;
    private final boolean reservedEntry;
    /** PAPER only: owner may run uncertified strategies on live data. Never affects LIVE execution. */
    private boolean requireCertification=true;

    // Retain deterministic fixture constructor; production injects the adapter below.
    public MindLivePaperBridge(JdbcTemplate jdbc,CustomerPaperOrderService orders,
            InstrumentMasterService instruments,MarketLastTickStore ticks,MarketSessionCalendar calendar,
            GoldenSourceRightsRepository rights,IntradayStrategyEligibilityService eligibility,
            MindBrokerPreferenceService preferences,Clock clock,boolean enabled,String ownerSubject,
            String ownerId,String roomId){
        this(jdbc,orders,instruments,ticks,calendar,rights,eligibility,preferences,clock,
                enabled,ownerSubject,ownerId,roomId,null,false,true);
    }

    private in.aitradingsystem.provider.trendlyne.TrendlyneMindResearchFlows trendlyne;
    private boolean trendlyneFilter;

    /** Optional Trendlyne research context. ANNOTATE (default) records the effect on each
     * entry; FILTER additionally skips entries whose stored evidence is CAUTION. Trendlyne
     * can never create an entry or set a price. */
    private in.aitradingsystem.marketdata.MarketBoardService board;
    @Autowired(required=false)
    void setBoard(in.aitradingsystem.marketdata.MarketBoardService board){this.board=board;}

    @Autowired(required=false)
    void setTrendlyne(in.aitradingsystem.provider.trendlyne.TrendlyneMindResearchFlows trendlyne,
            @Value("${app.mind.live-paper.trendlyne-filter:false}") boolean filter){
        this.trendlyne=trendlyne;this.trendlyneFilter=filter;
    }

    @Autowired
    public MindLivePaperBridge(JdbcTemplate jdbc,CustomerPaperOrderService orders,
            InstrumentMasterService instruments,MarketLastTickStore ticks,MarketSessionCalendar calendar,
            GoldenSourceRightsRepository rights,IntradayStrategyEligibilityService eligibility,
            MindBrokerPreferenceService preferences,Clock clock,
            @Value("${app.mind.live-paper.enabled:false}") boolean enabled,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject,
            @Value("${app.mind.live-paper.owner-id:}") String ownerId,
            @Value("${app.mind.live-paper.room-id:}") String roomId,
            MindPaperEntryCapitalService capital,
            @Value("${app.mind.live-paper.reserved-entry:false}") boolean reservedEntry,
            @Value("${app.mind.live-paper.require-certification:true}") boolean requireCertification){
        this.jdbc=jdbc;this.orders=orders;this.instruments=instruments;this.ticks=ticks;
        this.calendar=calendar;this.rights=rights;this.eligibility=eligibility;
        this.preferences=preferences;this.clock=clock;this.enabled=enabled;
        this.ownerSubject=ownerSubject;
        this.capital=capital;this.reservedEntry=reservedEntry;
        this.requireCertification=requireCertification;
        this.owner=ownerId.isBlank()?null:UUID.fromString(ownerId);
        this.room=roomId.isBlank()?null:UUID.fromString(roomId);
    }

    record Signal(UUID id,long instrument,UUID catalogue,String symbol,String strategy,String provider,
            String revision,String direction,Instant evaluated,Instant expires,
            BigDecimal reference,BigDecimal stop,BigDecimal target) {}
    record Wallet(long initial,long cash,long realized,boolean unlimited) {
        Wallet(long initial,long cash,long realized){this(initial,cash,realized,false);}
    }
    record Trade(UUID signal,long instrument,int quantity,BigDecimal stop,BigDecimal target,
            UUID entry,Instant enteredAt) {}
    public record Outcome(String state,UUID signalId,UUID orderId) {}
    private static Outcome result(String state,UUID signal){return new Outcome(state,signal,null);}

    public boolean configured(){return enabled&&owner!=null&&room!=null&&!ownerSubject.isBlank();}

    /** Only the existing configured owner's room is eligible for recovery.
     * Recovery is independent of the entry kill switch: it returns virtual cash,
     * never creates an order, and does not need the reservation entry flag.
     */
    public int recoverExpiredReservations(){
        if(!configured()||capital==null)return 0;
        Boolean authorized=jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM customer_trading_room r JOIN app_user u ON u.id=r.user_id
            WHERE r.id=? AND r.user_id=? AND r.mode='PAPER' AND r.focus='INTRADAY'
              AND r.market_scope='EQUITY' AND r.status='PAPER_FUNDED'
              AND u.status='ACTIVE' AND u.role='CUSTOMER'
              AND EXISTS(SELECT 1 FROM app_auth_identity i WHERE i.user_id=u.id
                AND i.provider='cognito' AND i.subject=?))
            """,Boolean.class,room,owner,ownerSubject);
        if(!Boolean.TRUE.equals(authorized))return 0;
        return capital.recoverExpired(owner,room);
    }

    public List<UUID> candidates(){
        if(!configured())return List.of();
        Instant now=clock.instant();
        if(!requireCertification){
            return jdbc.query("""
                SELECT s.signal_id FROM mind_live_research_signal s
                WHERE s.direction='LONG' AND s.decision_posture='RESEARCH_ONLY'
                  AND s.evaluated_at<=? AND s.expires_at>?
                  AND NOT EXISTS(SELECT 1 FROM mind_live_paper_trade t
                    WHERE t.user_id=? AND t.room_id=? AND t.signal_id=s.signal_id)
                ORDER BY s.evaluated_at DESC,s.signal_id LIMIT 20
                """,(rs,n)->rs.getObject(1,UUID.class),Timestamp.from(now),Timestamp.from(now),owner,room);
        }
        return jdbc.query("""
            SELECT s.signal_id FROM mind_live_research_signal s
            JOIN mind_live_paper_contract c ON c.strategy_id='strategy.'||s.strategy_id
              AND c.evaluator_revision=s.evaluator_revision AND c.provider=s.data_provider
              AND c.execution_contract=?
            WHERE s.direction='LONG' AND s.decision_posture='RESEARCH_ONLY'
              AND s.evaluated_at<=? AND s.expires_at>?
              AND c.approved_at<=? AND c.expires_at>? AND c.revoked_at IS NULL
              AND NOT EXISTS(SELECT 1 FROM mind_live_paper_trade t
                WHERE t.user_id=? AND t.room_id=? AND t.signal_id=s.signal_id)
            ORDER BY s.evaluated_at DESC,s.signal_id LIMIT 20
            """,(rs,n)->rs.getObject(1,UUID.class),CONTRACT,Timestamp.from(now),Timestamp.from(now),
            Timestamp.from(now),Timestamp.from(now),owner,room);
    }
    public List<UUID> openTrades(){
        if(!configured())return List.of();
        return jdbc.query("""
            SELECT signal_id FROM mind_live_paper_trade WHERE user_id=? AND room_id=?
            AND exit_order_id IS NULL ORDER BY entry_at LIMIT 100
            """,(rs,n)->rs.getObject(1,UUID.class),owner,room);
    }

    /** Serialize with the existing wallet transaction; no separate simulated balance. */
    private Wallet lockWallet(boolean entry){
        if(!configured())return null;
        var mode=jdbc.query("""
            SELECT active_mode,order_execution_mode FROM trading_execution_mode WHERE id=1 FOR SHARE
            """,(rs,n)->rs.getString(1)+":"+rs.getString(2));
        // Manual mode stops new automated entries. An already owned PAPER trade
        // still needs its protective stop, target and session exit reconciled.
        if(!mode.equals(List.of("PAPER:AUTOMATED"))
                && (entry||!mode.equals(List.of("PAPER:MANUAL"))))return null;
        var halt=jdbc.query("SELECT new_orders_halted FROM trading_control WHERE id=1 FOR SHARE",
            (rs,n)->rs.getBoolean(1));
        // The global control halts new entries, not liquidation of an existing
        // exact owned PAPER position. Mode, owner and explicit room pause still apply.
        if(halt.size()!=1||(entry&&halt.getFirst()))return null;
        // Match the immediate-fill catalogue-before-wallet lock order.
        if(!jdbc.query("SELECT singleton_id FROM instrument_catalogue_state WHERE singleton_id=1 FOR SHARE",
                (rs,n)->rs.getInt(1)).equals(List.of(1)))return null;
        var wallets=jdbc.query("""
            SELECT w.initial_cash_paise,w.available_cash_paise,w.realized_pnl_paise,COALESCE(r.mind_engine='EQUITY_INTRADAY',FALSE)
            FROM customer_paper_account w JOIN customer_trading_room r
              ON r.id=w.room_id AND r.user_id=w.user_id
            JOIN app_user u ON u.id=w.user_id
            WHERE w.user_id=? AND w.room_id=? AND r.mode='PAPER' AND r.focus='INTRADAY'
              AND r.market_scope='EQUITY' AND r.status='PAPER_FUNDED' AND r.archived_at IS NULL AND w.halted=FALSE
              AND u.status='ACTIVE' AND u.role='CUSTOMER'
              AND EXISTS(SELECT 1 FROM app_auth_identity i WHERE i.user_id=u.id
                AND i.provider='cognito' AND i.subject=?)
            FOR UPDATE OF w
            """,(rs,n)->new Wallet(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getBoolean(4)),owner,room,ownerSubject);
        return wallets.size()==1?wallets.getFirst():null;
    }

    @Transactional
    public Outcome enter(UUID signalId){
        Wallet wallet=lockWallet(true);
        if(wallet==null)return result("AUTOMATION_OR_ROOM_DISABLED",signalId);
        var pref=preferences.get(owner);
        if(pref==null||!pref.valid()||"NONE".equals(pref.defaultBroker()))return result("EXECUTION_ACCOUNT_DISABLED",signalId);
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM mind_live_paper_trade WHERE user_id=? AND room_id=? AND signal_id=?)
            """,Boolean.class,owner,room,signalId)))return result("ALREADY_PROCESSED",signalId);
        var signals=jdbc.query("""
            SELECT signal_id,instrument_id,catalogue_version,trading_symbol,strategy_id,data_provider,
                evaluator_revision,direction,evaluated_at,expires_at,reference_price,invalidation_price,target_price
            FROM mind_live_research_signal WHERE signal_id=? AND decision_posture='RESEARCH_ONLY'
            """,(rs,n)->new Signal(rs.getObject(1,UUID.class),rs.getLong(2),rs.getObject(3,UUID.class),
            rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),
            rs.getTimestamp(9).toInstant(),rs.getTimestamp(10).toInstant(),rs.getBigDecimal(11),
            rs.getBigDecimal(12),rs.getBigDecimal(13)),signalId);
        if(signals.size()!=1)return result("SIGNAL_UNAVAILABLE",signalId);
        Signal s=signals.getFirst();
        Instant now=clock.instant();
        if(!"LONG".equals(s.direction())||s.evaluated().isAfter(now)||!now.isBefore(s.expires()))
            return result("SIGNAL_INELIGIBLE",signalId);
        if(!calendar.isInsideCashSession(now)||!now.isBefore(sessionClose(now).minusSeconds(1800)))
            return result("ENTRY_WINDOW_CLOSED",signalId);
        if(requireCertification&&(!eligibility.executableForPaper("strategy."+s.strategy())||!contractValid(s,now)))
            return result("EXACT_PAPER_CONTRACT_NOT_CERTIFIED",signalId);
        if(!rights.isPermitted(s.provider(),"live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
                ||!rights.isPermitted(s.provider(),"live_equity",GoldenSourceRightsRepository.Use.RAW_RETENTION,now))
            return result("SOURCE_USE_UNAVAILABLE",signalId);
        var instrument=instruments.requireActiveInstrument(s.instrument());
        if(!s.catalogue().equals(instrument.catalogueVersion())||!s.symbol().equals(instrument.tradingSymbol())
                ||!"NSE".equals(instrument.exchange()))return result("INSTRUMENT_CHANGED",signalId);
        if(position(s.instrument())>0||Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM mind_live_paper_trade WHERE room_id=? AND instrument_id=?
                AND exit_order_id IS NULL)
            """,Boolean.class,room,s.instrument())))return result("POSITION_ALREADY_OPEN",signalId);
        Integer open=jdbc.queryForObject("""
            SELECT count(*)::integer FROM mind_live_paper_trade
            WHERE user_id=? AND room_id=? AND exit_order_id IS NULL
            """,Integer.class,owner,room);
        // PAPER automation has no open-trade cap; paper cash and per-trade sizing still apply.
        if(open==null)return result("OPEN_TRADE_LIMIT",signalId);
        in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict.Verdict tl=null;
        if(trendlyne!=null){
            try{tl=trendlyne.intraday(s.symbol());}catch(RuntimeException unavailable){tl=null;}
            if(trendlyneFilter&&tl!=null&&tl.effect()==in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict.Effect.CAUTION)
                return result("TRENDLYNE_CAUTION",signalId);
        }
        BigDecimal quote=quote(s.instrument(),now);
        if(!entryPriceValid(quote,s.reference(),s.stop(),s.target()))return result("QUOTE_OR_PROTECTION_INVALID",signalId);
        // Use a marketable tick-aligned limit no higher than the observed quote.
        BigDecimal limit=aligned(quote,instrument.tickSize(),RoundingMode.UNNECESSARY);
        // No paper wallet: size comes from the room's rule (fixed risk to the stop, capped investment).
        var sized=PaperSizingPolicy.equity(ENGINE,limit,s.stop(),limit.multiply(COST_PER_SHARE_RATE));
        int qty=sized.quantity();
        if(qty<1)return result("SIZING_"+sized.skipReason(),signalId);
        CustomerPaperOrderService.Receipt fill;
        if(reservedEntry){
            if(capital==null)return result("RESERVATION_GATE_UNAVAILABLE",signalId);
            var setup=new PositionSizeRequest(s.instrument(),"NSE",s.symbol(),limit,s.stop(),s.target(),
                    s.strategy(),TradingStyle.INTRADAY);
            var reserved=capital.reserveAndFill(owner,room,signalId,setup,qty,instrument.lotSize(),s.expires());
            if(reserved.isEmpty())return result("PORTFOLIO_OR_RESERVATION_BLOCKED",signalId);
            fill=reserved.get();
            int planned=fill.quantity();
            if(planned<1||planned>qty)throw new IllegalStateException("Reserved fill quantity mismatch");
            qty=planned;
        }else{
            fill=orders.submit(owner,room,"mind-entry-"+signalId,s.instrument(),"BUY",qty,limit);
        }
        // A concurrently updated quote can improve the limit but cannot cross the protective stop.
        // Throw to roll back BOTH the fill and bridge state atomically.
        Instant filledAt=clock.instant();
        if(!entryPriceValid(fill.fillPrice(),s.reference(),s.stop(),s.target())||fill.quantity()!=qty
                ||!filledAt.isBefore(s.expires())||!calendar.isInsideCashSession(filledAt)
                ||(requireCertification&&(!eligibility.executableForPaper("strategy."+s.strategy())||!contractValid(s,filledAt)))
                ||!rights.isPermitted(s.provider(),"live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,filledAt)
                ||!rights.isPermitted(s.provider(),"live_equity",GoldenSourceRightsRepository.Use.RAW_RETENTION,filledAt))
            throw new IllegalStateException("Entry fill no longer qualified");
        long plannedRisk=PaperSizingPolicy.paise(fill.fillPrice().subtract(s.stop())
            .add(fill.fillPrice().multiply(COST_PER_SHARE_RATE)).multiply(BigDecimal.valueOf(qty)));
        jdbc.update("""
            INSERT INTO mind_live_paper_trade(user_id,room_id,signal_id,instrument_id,quantity,
                stop_price,target_price,entry_order_id,entry_at,planned_risk_paise,sizing_rule)
            VALUES (?,?,?,?,?,?,?,?,?,?,?)
            """,owner,room,signalId,s.instrument(),qty,s.stop(),s.target(),fill.id(),Timestamp.from(fill.createdAt()),
            plannedRisk,ENGINE+":FIXED_RISK");
        if(tl!=null){
            String reasons=String.join("; ",tl.reasons());
            jdbc.update("UPDATE mind_live_paper_trade SET trendlyne_effect=?,trendlyne_reasons=?,trendlyne_as_of=? WHERE room_id=? AND signal_id=?",
                (trendlyneFilter?"FILTER:":"ANNOTATE:")+tl.effect().name(),reasons.length()>500?reasons.substring(0,500):reasons,
                tl.providerAsOf()==null?null:java.sql.Date.valueOf(tl.providerAsOf()),room,signalId);
        }
        return new Outcome("ENTRY_FILLED",signalId,fill.id());
    }

    /** Existing positions remain protected even if a research certificate expires. */
    @Transactional
    public Outcome exit(UUID signalId){
        if(lockWallet(false)==null)return result("AUTOMATION_OR_ROOM_DISABLED",signalId);
        var trades=jdbc.query("""
            SELECT signal_id,instrument_id,quantity,stop_price,target_price,entry_order_id,entry_at
            FROM mind_live_paper_trade WHERE user_id=? AND room_id=? AND signal_id=? AND exit_order_id IS NULL
            """,(rs,n)->new Trade(rs.getObject(1,UUID.class),rs.getLong(2),rs.getInt(3),rs.getBigDecimal(4),
            rs.getBigDecimal(5),rs.getObject(6,UUID.class),rs.getTimestamp(7).toInstant()),owner,room,signalId);
        if(trades.size()!=1)return result("NO_OPEN_TRADE",signalId);
        Trade trade=trades.getFirst();
        // Do not liquidate manually modified holdings. Require the exact original position.
        if(position(trade.instrument())!=trade.quantity()||Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM customer_paper_manual_order WHERE user_id=? AND room_id=?
                AND instrument_id=? AND id<>? AND created_at>=?)
            """,Boolean.class,owner,room,trade.instrument(),trade.entry(),Timestamp.from(trade.enteredAt()))))
            return result("POSITION_RECONCILIATION_REQUIRED",signalId);
        Instant now=clock.instant();
        if(!calendar.isInsideCashSession(now))return result("MARKET_CLOSED",signalId);
        BigDecimal quote=quote(trade.instrument(),now);
        if(quote==null)return barExit(trade,signalId,now);
        String reason=exitReason(quote,trade.stop(),trade.target(),sessionExitRequired(now,trade.enteredAt(),sessionClose(now)));
        if(reason==null)return result("HOLD",signalId);
        var instrument=instruments.requireActiveInstrument(trade.instrument());
        var limit=aligned(quote,instrument.tickSize(),RoundingMode.UNNECESSARY);
        var fill=orders.submit(owner,room,"mind-exit-"+signalId,trade.instrument(),"SELL",trade.quantity(),limit);
        if(fill.quantity()!=trade.quantity())throw new IllegalStateException("Exit quantity mismatch");
        int changed=jdbc.update("""
            UPDATE mind_live_paper_trade SET exit_order_id=?,exit_reason=?,exit_at=?
            WHERE user_id=? AND room_id=? AND signal_id=? AND exit_order_id IS NULL
            """,fill.id(),reason,Timestamp.from(fill.createdAt()),owner,room,signalId);
        if(changed!=1)throw new IllegalStateException("Exit reconciliation failed");
        return new Outcome(reason,signalId,fill.id());
    }

    /**
     * Live feed outage fallback: use the latest completed 5-minute bar that ended after entry
     * (any verified source, at most 20 minutes old). Stop is checked before target (conservative).
     * Session exit uses that bar's close. Exits at the protective level itself, never better.
     */
    private Outcome barExit(Trade trade,UUID signalId,Instant now){
        record Bar(BigDecimal high,BigDecimal low,BigDecimal close,Instant end){}
        var bars=jdbc.query("""
            SELECT high_price,low_price,close_price,candle_time + interval '5 minutes'
            FROM market_candle WHERE instrument_id=? AND interval='FIVE_MINUTE'
              AND candle_time + interval '5 minutes' <= ? AND candle_time + interval '5 minutes' > ?
              AND candle_time + interval '5 minutes' > ?
            ORDER BY candle_time DESC LIMIT 1
            """,(rs,n)->new Bar(rs.getBigDecimal(1),rs.getBigDecimal(2),rs.getBigDecimal(3),rs.getTimestamp(4).toInstant()),
            trade.instrument(),Timestamp.from(now),Timestamp.from(trade.enteredAt()),
            Timestamp.from(now.minusSeconds(1200)));
        if(bars.isEmpty())return result("FRESH_QUOTE_UNAVAILABLE",signalId);
        Bar bar=bars.getFirst();
        String reason;BigDecimal price;
        if(bar.low().compareTo(trade.stop())<=0){reason="STOP_LOSS";price=trade.stop();}
        else if(bar.high().compareTo(trade.target())>=0){reason="TARGET";price=trade.target();}
        else if(sessionExitRequired(now,trade.enteredAt(),sessionClose(now))){reason="SESSION_EXIT";price=bar.close();}
        else return result("HOLD",signalId);
        var instrument=instruments.requireActiveInstrument(trade.instrument());
        var limit=aligned(price,instrument.tickSize(),RoundingMode.DOWN);
        var fill=orders.submitProtectiveExitAtVerifiedBar(owner,room,"mind-exit-"+signalId,trade.instrument(),
                trade.quantity(),limit,bar.end());
        if(fill.quantity()!=trade.quantity())throw new IllegalStateException("Exit quantity mismatch");
        int changed=jdbc.update("""
            UPDATE mind_live_paper_trade SET exit_order_id=?,exit_reason=?,exit_at=?
            WHERE user_id=? AND room_id=? AND signal_id=? AND exit_order_id IS NULL
            """,fill.id(),reason,Timestamp.from(fill.createdAt()),owner,room,signalId);
        if(changed!=1)throw new IllegalStateException("Exit reconciliation failed");
        return new Outcome(reason+"_BAR",signalId,fill.id());
    }

    private boolean contractValid(Signal s,Instant now){
        return jdbc.query("""
            SELECT c.strategy_id FROM mind_live_paper_contract c
            JOIN intraday_strategy_eligibility e ON e.strategy_id=c.strategy_id
            WHERE c.strategy_id=? AND c.evaluator_revision=? AND c.provider=? AND c.execution_contract=?
                AND c.approved_at<=? AND c.expires_at>? AND c.revoked_at IS NULL
                AND e.certification_status='CERTIFIED' AND e.paper_ready=TRUE AND e.data_readiness='READY'
                AND e.certification_expires_at>?
            FOR SHARE OF c,e
            """,(rs,n)->rs.getString(1),"strategy."+s.strategy(),s.revision(),s.provider(),CONTRACT,
            Timestamp.from(now),Timestamp.from(now),Timestamp.from(now)).size()==1;
    }
    private int position(long instrument){
        return jdbc.query("""
            SELECT quantity FROM customer_paper_manual_position WHERE user_id=? AND room_id=? AND instrument_id=?
            """,(rs,n)->rs.getInt(1),owner,room,instrument).stream().findFirst().orElse(0);
    }
    private Instant sessionClose(Instant now){return calendar.session(now.atZone(INDIA).toLocalDate()).close().toInstant();}
    private BigDecimal quote(long instrument,Instant now){
        var tick=ticks.lastFor(List.of(instrument)).get(instrument);
        if(tick==null||tick.ltp()==null||tick.ltp().signum()<=0||tick.exchangeAt()==null
                ||tick.exchangeAt().isAfter(now)||tick.exchangeAt().isBefore(now.minusSeconds(15))
                ||!calendar.isInsideCashSession(tick.exchangeAt()))return null;
        return tick.ltp();
    }
    static boolean entryPriceValid(BigDecimal quote,BigDecimal reference,BigDecimal stop,BigDecimal target){
        return quote!=null&&reference!=null&&reference.signum()>0&&stop!=null&&target!=null
                &&stop.signum()>0&&quote.compareTo(stop)>0&&quote.compareTo(target)<0
                &&quote.subtract(reference).abs().compareTo(reference.multiply(MAX_DIVERGENCE))<=0;
    }
    static BigDecimal aligned(BigDecimal price,BigDecimal tick,RoundingMode mode){
        if(tick==null||tick.signum()<=0)throw new IllegalArgumentException("Verified tick size required");
        return price.divide(tick,0,mode).multiply(tick).stripTrailingZeros();
    }
    /** Trade card at entry: checks passed, sizing and market backdrop. Runs in its own transaction
     * after the fill commits, so evidence can never undo or block a paper trade. */
    @Transactional
    public void recordEntryEvidence(UUID signalId){
        var rows=jdbc.query("""
            SELECT t.quantity,t.stop_price,o.fill_price,s.reference_price,t.trendlyne_effect,t.planned_risk_paise
            FROM mind_live_paper_trade t JOIN customer_paper_manual_order o ON o.id=t.entry_order_id
            JOIN mind_live_research_signal s ON s.signal_id=t.signal_id
            WHERE t.room_id=? AND t.signal_id=? AND t.entry_context IS NULL
            """,(rs,n)->new Object[]{rs.getInt(1),rs.getBigDecimal(2),rs.getBigDecimal(3),rs.getBigDecimal(4),
                rs.getString(5),rs.getObject(6)},room,signalId);
        if(rows.size()!=1)return;
        var r=rows.getFirst();
        int qty=(Integer)r[0];BigDecimal stop=(BigDecimal)r[1],fill=(BigDecimal)r[2],reference=(BigDecimal)r[3];
        var ctx=new java.util.LinkedHashMap<String,Object>();
        var checks=new java.util.LinkedHashMap<String,Object>();
        checks.put("priceDriftPercent",SignalFeatures.round(fill.subtract(reference).abs()
            .multiply(BigDecimal.valueOf(100)).divide(reference,4,RoundingMode.HALF_UP).doubleValue(),2));
        checks.put("maxPriceDriftPercent",3);
        checks.put("insideProtection",true);
        checks.put("entryWindow","Session open, more than 30 minutes before close");
        checks.put("certifiedStrategy",requireCertification);
        checks.put("trendlyne",r[4]==null?"NOT_CHECKED":r[4]);
        ctx.put("checks",checks);
        var sizing=new java.util.LinkedHashMap<String,Object>();
        sizing.put("rule",ENGINE+":FIXED_RISK");
        sizing.put("riskPerTradePaise",PaperSizingPolicy.rule(ENGINE).riskPaise());
        sizing.put("maxInvestPaise",PaperSizingPolicy.rule(ENGINE).maxInvestPaise());
        sizing.put("quantity",qty);
        sizing.put("investPaise",PaperSizingPolicy.paise(fill.multiply(BigDecimal.valueOf(qty))));
        if(r[5]!=null)sizing.put("plannedRiskPaise",r[5]);
        sizing.put("stopDistancePercent",SignalFeatures.round(fill.subtract(stop).multiply(BigDecimal.valueOf(100))
            .divide(fill,4,RoundingMode.HALF_UP).doubleValue(),2));
        ctx.put("sizing",sizing);
        ctx.put("backdrop",backdrop());
        jdbc.update("UPDATE mind_live_paper_trade SET entry_context=?::jsonb WHERE room_id=? AND signal_id=?",
            MindLiveResearchSignalStore.json(ctx),room,signalId);
    }

    /** Trade card at exit: how far the trade went for and against Mind while open. Own transaction. */
    @Transactional
    public void recordExitEvidence(UUID signalId){
        var rows=jdbc.query("""
            SELECT t.instrument_id,t.entry_at,t.exit_at,e.fill_price,x.fill_price
            FROM mind_live_paper_trade t JOIN customer_paper_manual_order e ON e.id=t.entry_order_id
            JOIN customer_paper_manual_order x ON x.id=t.exit_order_id
            WHERE t.room_id=? AND t.signal_id=? AND t.exit_context IS NULL
            """,(rs,n)->new Object[]{rs.getLong(1),rs.getTimestamp(2),rs.getTimestamp(3),rs.getBigDecimal(4),rs.getBigDecimal(5)},
            room,signalId);
        if(rows.size()!=1)return;
        var r=rows.getFirst();
        BigDecimal entry=(BigDecimal)r[3],exitPrice=(BigDecimal)r[4];
        var range=jdbc.query("""
            SELECT max(m.high),min(m.low),count(*) FROM market_candle m
            JOIN instrument_master i ON i.exchange=m.exchange AND i.symbol_token=m.symbol_token
            WHERE i.instrument_id=? AND m.interval='FIVE_MINUTE' AND m.candle_time>=? AND m.candle_time<?
            """,(rs,n)->new Object[]{rs.getBigDecimal(1),rs.getBigDecimal(2),rs.getInt(3)},
            r[0],Timestamp.from(((Timestamp)r[1]).toInstant().minusSeconds(300)),r[2]);
        var ctx=new java.util.LinkedHashMap<String,Object>();
        ctx.put("entryPrice",entry);
        ctx.put("exitPrice",exitPrice);
        if(!range.isEmpty()&&range.getFirst()[0]!=null&&entry!=null&&entry.signum()>0){
            var high=(BigDecimal)range.getFirst()[0];var low=(BigDecimal)range.getFirst()[1];
            ctx.put("bestPrice",high);ctx.put("worstPrice",low);
            ctx.put("bestPercent",SignalFeatures.round(high.subtract(entry).multiply(BigDecimal.valueOf(100)).divide(entry,4,RoundingMode.HALF_UP).doubleValue(),2));
            ctx.put("worstPercent",SignalFeatures.round(low.subtract(entry).multiply(BigDecimal.valueOf(100)).divide(entry,4,RoundingMode.HALF_UP).doubleValue(),2));
            ctx.put("candlesObserved",range.getFirst()[2]);
        }
        ctx.put("backdrop",backdrop());
        jdbc.update("UPDATE mind_live_paper_trade SET exit_context=?::jsonb WHERE room_id=? AND signal_id=?",
            MindLiveResearchSignalStore.json(ctx),room,signalId);
    }

    /** Nifty 50 breadth and average move from the market board, when it is available. */
    private java.util.Map<String,Object> backdrop(){
        var out=new java.util.LinkedHashMap<String,Object>();
        if(board==null)return out;
        try{
            var summary=board.summary();
            for(var seg:summary.segments()){
                if(!"NIFTY50".equals(seg.segment())||!seg.available()||seg.breadth()==null)continue;
                out.put("nifty50Advancers",seg.breadth().advancers());
                out.put("nifty50Decliners",seg.breadth().decliners());
                if(seg.avgChangePct()!=null)out.put("nifty50AvgChangePercent",seg.avgChangePct().doubleValue());
            }
        }catch(RuntimeException unavailable){
            out.put("unavailable",true);
        }
        return out;
    }

    /** Signals that were not traded, recorded once per room and signal with the reason. */
    @Transactional
    public void recordDecision(UUID signalId,String outcome){
        if(!configured()||signalId==null||outcome==null)return;
        if(java.util.Set.of("ENTRY_FILLED","ALREADY_PROCESSED","AUTOMATION_OR_ROOM_DISABLED","EXECUTION_ACCOUNT_DISABLED",
                "ENTRY_WINDOW_CLOSED","SIGNAL_UNAVAILABLE").contains(outcome))return;
        jdbc.update("""
            INSERT INTO mind_paper_decision(room_id,user_id,signal_id,engine,symbol,strategy_id,decided_at,outcome,detail)
            SELECT ?,?,s.signal_id,?,s.trading_symbol,s.strategy_id,now(),?,NULL
            FROM mind_live_research_signal s WHERE s.signal_id=?
            ON CONFLICT (room_id,signal_id) DO NOTHING
            """,room,owner,ENGINE,outcome.length()>80?outcome.substring(0,80):outcome,signalId);
    }

    /** Charges allowance per share (about 0.1% of price), counted in the loss at the stop. */
    static final BigDecimal COST_PER_SHARE_RATE=new BigDecimal("0.001");
    static final String ENGINE="EQUITY_INTRADAY";

    /** Restart catch-up: an intraday position that survived an earlier session
     * is due for square-off on the first fresh, marketable quote in the next
     * open cash session, without waiting for that session's closing window. */
    static boolean sessionExitRequired(Instant now,Instant entered,Instant close){
        if(now==null||entered==null||close==null)throw new IllegalArgumentException("Session evidence required");
        return entered.atZone(INDIA).toLocalDate().isBefore(now.atZone(INDIA).toLocalDate())
                ||!now.isBefore(close.minusSeconds(900));
    }
    static String exitReason(BigDecimal quote,BigDecimal stop,BigDecimal target,boolean closeWindow){
        if(quote.compareTo(stop)<=0)return "STOP_LOSS";
        if(quote.compareTo(target)>=0)return "TARGET";
        return closeWindow?"SESSION_EXIT":null;
    }
}
