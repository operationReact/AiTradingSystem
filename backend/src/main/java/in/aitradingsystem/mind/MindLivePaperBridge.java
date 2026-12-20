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
        int qty=quantity(wallet,limit,s.stop());
        if(qty<1)return result("RISK_OR_CASH_LIMIT",signalId);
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
        jdbc.update("""
            INSERT INTO mind_live_paper_trade(user_id,room_id,signal_id,instrument_id,quantity,
                stop_price,target_price,entry_order_id,entry_at) VALUES (?,?,?,?,?,?,?,?,?)
            """,owner,room,signalId,s.instrument(),qty,s.stop(),s.target(),fill.id(),Timestamp.from(fill.createdAt()));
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
    static int quantity(Wallet wallet,BigDecimal price,BigDecimal stop){
        // PAPER automation has no daily-loss stop; only paper cash and per-trade sizing apply.
        if(wallet.initial()<=0||(!wallet.unlimited()&&wallet.cash()<=0)||price.compareTo(stop)<=0)return 0;
        var initial=BigDecimal.valueOf(wallet.initial(),2);
        var cash=BigDecimal.valueOf(wallet.cash(),2);
        // Include conservative fee reserve; exact wallet and exposure checks are also in the order service.
        var feeReserve=new BigDecimal("2.00").add(price.multiply(new BigDecimal("0.002")));
        var risk=price.subtract(stop).add(feeReserve);
        var riskQty=initial.multiply(new BigDecimal("0.01")).divide(risk,0,RoundingMode.DOWN);
        var exposureQty=initial.multiply(new BigDecimal("0.20")).divide(price,0,RoundingMode.DOWN);
        var cashQty=cash.divide(price.add(feeReserve),0,RoundingMode.DOWN);
        var sized=riskQty.min(exposureQty).min(BigDecimal.valueOf(10000));
        return (wallet.unlimited()?sized:sized.min(cashQty)).intValueExact();
    }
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
