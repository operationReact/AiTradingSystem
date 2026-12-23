package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.UserAccountStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Actual PostgreSQL lease-fencing acceptance; research and orders are mocked.
 * No Upstox/provider calls, no order submission, no customer secrets.
 */
class CustomerMindFnoPaperAutomationLeaseIT extends AbstractPostgresIT {
    private static final Instant SESSION=Instant.parse("2026-11-16T04:00:00Z");

    @Autowired JdbcClient jdbc;
    @Autowired UserAccountStore users;
    @Autowired CustomerPaperWalletService wallets;

    private final CustomerPaperFnoCapabilityController capability=
        mock(CustomerPaperFnoCapabilityController.class);
    private final CustomerMindFnoPaperCycleService cycles=
        mock(CustomerMindFnoPaperCycleService.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final Clock clock=Clock.fixed(SESSION,ZoneOffset.UTC);

    private record Fixture(UUID owner,UUID room,CustomerMindFnoPaperAutomationService worker) {}

    private Fixture setup() { return setup(null,"INTRADAY"); }
    private Fixture setup(String roomName,String focus) {
        var suffix=UUID.randomUUID();
        UUID owner=users.createUser("lease-fno-"+suffix,"Lease verification",
            "lease-fno-"+suffix+"@example.test","test:customer").id();
        jdbc.sql("UPDATE app_user SET role='CUSTOMER' WHERE id=:owner")
            .param("owner",owner).update();
        UUID room=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO customer_trading_room
                (id,user_id,name,focus,planned_budget_inr,risk_preference,
                 mode,market_scope,status)
            VALUES (:room,:owner,:name,:focus,100000,'BALANCED',
                    'PAPER','FNO','DRAFT')
            """).param("room",room).param("owner",owner)
            .param("name",roomName==null?"Lease test "+suffix:roomName).param("focus",focus).update();
        wallets.activate(owner,room);
        when(capability.internalCapability(owner,room)).thenReturn(
            new CustomerPaperFnoCapabilityController.Capability(
                "SOURCE_CHECK_REQUIRED",true,true,false,List.of()));
        when(calendar.isInsideFnoSession(SESSION)).thenReturn(true);
        var worker=new CustomerMindFnoPaperAutomationService(
            jdbc,capability,cycles,clock,calendar);
        assertThat(worker.setEnabled(owner,room,true).enabled()).isTrue();
        return new Fixture(owner,room,worker);
    }

    private CustomerMindFnoPaperCycleService.CycleResult result(UUID room) {
        return new CustomerMindFnoPaperCycleService.CycleResult(
            "mind.fno-paper-cycle.v1",SESSION,room,
            "NO_TRADE","NO_NEW_CROSSOVER","NONE",
            null,null,null,null,null,null,null,false);
    }

    private int journalCount(UUID room) {
        return jdbc.sql("""
            SELECT COUNT(*) FROM mind_fno_paper_cycle_event WHERE room_id=:room
            """).param("room",room).query(Integer.class).single();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void profiledForwardEvidenceRequiresBothReceiptsAndProfileCannotChange(){
        var f=setup();
        UUID verified=UUID.randomUUID(), unaudited=UUID.randomUUID();
        String profile=MindOptionExitPolicy.RANGE.snapshot();
        for(var id:List.of(verified,unaudited)){
            var at=SESSION.plusSeconds(id.equals(verified)?0:60);
            jdbc.sql("""
                INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,
                    locked_paise,entry_flow_paise,entry_fees_paise,created_at,entry_regime,exit_profile,
                    closed_at,exit_flow_paise,exit_fees_paise,realized_pnl_paise)
                VALUES(:id,:room,:owner,'strategy.STR-196',:at,DATE '2026-11-26',10000,100,1,:at,'RANGE',
                    :profile,:closed,-50,1,48)
                """).param("id",id).param("room",f.room()).param("owner",f.owner())
                .param("at",java.sql.Timestamp.from(at)).param("closed",java.sql.Timestamp.from(at.plusSeconds(20)))
                .param("profile",profile).update();
            for(var action:id.equals(verified)?List.of("ENTER","EXIT"):List.of("ENTER")){
                jdbc.sql("""
                    INSERT INTO mind_fno_paper_cycle_event(id,room_id,user_id,evaluated_at,status,reason_code,action,fill_id)
                    VALUES(:id,:room,:owner,:at,'FILLED_RECONCILED','TEST_RECEIPT',:action,:fill)
                    """).param("id",UUID.randomUUID()).param("room",f.room()).param("owner",f.owner())
                    .param("at",java.sql.Timestamp.from(at)).param("action",action).param("fill",id).update();
            }
        }
        var evidence=f.worker().analytics(f.owner(),f.room()).forwardEvidence();
        assertThat(evidence).hasSize(1);
        assertThat(evidence.getFirst().trainingCount()).isEqualTo(1);
        assertThat(evidence.getFirst().validationCount()).isZero();
        org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.sql("""
            UPDATE mind_option_paper_basket SET exit_profile=:profile WHERE id=:id
            """).param("profile",MindOptionExitPolicy.LEGACY.snapshot()).param("id",verified).update())
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void positionalOpportunityAuditAcceptsPositionalReceiptsAndNeverMixesIntraday(){
        var f=setup("Mind Auto · F&O Positional","SWING");
        org.springframework.test.util.ReflectionTestUtils.setField(f.worker(),"forwardOwner",f.owner().toString());
        String symbol="NSE_INDEX|Test "+UUID.randomUUID();
        var now=java.sql.Timestamp.from(Instant.now().minusSeconds(10));
        for(String engine:List.of("OPTIONS_INTRADAY","OPTIONS_POSITIONAL")){
            jdbc.sql("""
                INSERT INTO mind_engine_observation(engine,cycle_at,evaluated_at,symbol,strategy,status,signal,reason,source,bar_at,revision,option_plan)
                VALUES(:engine,:at,:at,:symbol,'strategy.STR-181','RESEARCH_CANDIDATE','STRUCTURE_SETUP','TEST_DAILY_PLAN','UPSTOX_RESEARCH',:at,'option-structure-analysis-v1','{}'::jsonb)
                """).param("engine",engine).param("at",now).param("symbol",symbol).update();
        }
        jdbc.sql("""
            INSERT INTO mind_option_forward_attempt(room_id,user_id,engine,cycle_at,symbol,strategy,attempted_at,status,reason)
            VALUES(:room,:owner,'OPTIONS_POSITIONAL',:at,:symbol,'strategy.STR-181',:at,'NO_TRADE','TEST_POSITIONAL_RECEIPT')
            """).param("room",f.room()).param("owner",f.owner()).param("at",now).param("symbol",symbol).update();
        assertThat(f.worker().opportunityAudit(f.owner(),f.room()).stream().filter(row->symbol.equals(row.symbol())).toList())
            .singleElement().satisfies(row->{
                assertThat(row.executionStatus()).isEqualTo("NO_TRADE");
                assertThat(row.executionReason()).isEqualTo("TEST_POSITIONAL_RECEIPT");
            });
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void quoteOnlyRejectionIsRetriedWhileFreshButRiskRejectionStaysFinal(){
        var f=setup("Mind Auto · F&O Intraday","INTRADAY");
        String engine="OPTIONS_INTRADAY",symbol="NSE_INDEX|Test "+UUID.randomUUID();
        var evaluated=SESSION.plusSeconds(600);
        jdbc.sql("""
            INSERT INTO mind_engine_observation(engine,cycle_at,evaluated_at,symbol,strategy,status,signal,reason,source,bar_at,revision,option_plan)
            VALUES('OPTIONS_INTRADAY',:at,:at,:symbol,'strategy.STR-196','RESEARCH_CANDIDATE','STRUCTURE_SETUP','RANGE','UPSTOX_RESEARCH',:at,'option-structure-analysis-v1','{}'::jsonb)
            """).param("at",java.sql.Timestamp.from(evaluated)).param("symbol",symbol).update();
        java.util.function.Function<Instant,List<MindOptionBasketService.ForwardKey>> due=at->
            MindOptionBasketService.forwardKeys(jdbc,f.room(),engine,at).stream().filter(k->symbol.equals(k.symbol())).toList();
        var first=evaluated.plusSeconds(2);
        assertThat(due.apply(first)).singleElement().satisfies(k->assertThat(k.retried()).isFalse());
        var key=due.apply(first).getFirst();
        assertThat(MindOptionBasketService.recordForwardAttempt(jdbc,f.room(),f.owner(),engine,key,first,
            "NO_TRADE","OPTIONS_ENTRY_QUOTE_CHANGED",null)).isEqualTo(1);
        assertThat(due.apply(first.plusSeconds(1))).isEmpty();
        assertThat(due.apply(first.plusSeconds(5))).singleElement().satisfies(k->assertThat(k.retried()).isTrue());
        assertThat(due.apply(evaluated.plusSeconds(91))).isEmpty();
        assertThat(MindOptionBasketService.recordForwardAttempt(jdbc,f.room(),f.owner(),engine,key,first.plusSeconds(5),
            "NO_TRADE","BASKET_RISK_BUDGET_EXCEEDED",null)).isEqualTo(1);
        assertThat(due.apply(first.plusSeconds(20))).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM mind_option_forward_attempt WHERE room_id=:room")
            .param("room",f.room()).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void losingStrategyIsPausedToOneTrialADayWithoutAffectingOthers(){
        var f=setup("Mind Auto · F&O Intraday","INTRADAY");
        String index="NSE_INDEX|Nifty 50";
        java.util.function.BiFunction<String,Instant,String> verdict=(strategy,at)->
            MindOptionOutcomeGate.verdict(jdbc,f.owner(),f.room(),strategy,index,"RANGE",at);
        for(int i=0;i<8;i++){
            if(i==7)assertThat(verdict.apply("strategy.STR-196",SESSION.plusSeconds(7000))).isNull();
            var at=SESSION.plusSeconds(i*60L);
            for(var row:java.util.Map.of("strategy.STR-196",-500,"strategy.STR-198",400).entrySet())
                jdbc.sql("""
                    INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,
                        locked_paise,entry_flow_paise,entry_fees_paise,created_at,entry_regime,exit_profile,
                        closed_at,exit_flow_paise,exit_fees_paise,realized_pnl_paise,underlying_key,underlying_symbol,monitor_reason)
                    VALUES(:id,:room,:owner,:strategy,:at,DATE '2026-11-26',10000,100,1,:at,'RANGE',
                        :profile,:closed,-50,1,:pnl,:index,'NIFTY',:reason)
                    """).param("id",UUID.randomUUID()).param("room",f.room()).param("owner",f.owner()).param("strategy",row.getKey())
                    .param("at",java.sql.Timestamp.from(at)).param("closed",java.sql.Timestamp.from(at.plusSeconds(20)))
                    .param("profile",MindOptionExitPolicy.RANGE.snapshot()).param("pnl",row.getValue()).param("index",index)
                    .param("reason",row.getValue()<0?"OPTIONS_STOP_LOSS":"OPTIONS_PROFIT_TARGET").update();
        }
        assertThat(verdict.apply("strategy.STR-196",SESSION.plusSeconds(600))).isEqualTo(MindOptionOutcomeGate.COOLING_OFF);
        assertThat(verdict.apply("strategy.STR-196",SESSION.plusSeconds(7000))).isEqualTo(MindOptionOutcomeGate.PAUSED);
        assertThat(verdict.apply("strategy.STR-196",SESSION.plusSeconds(86400))).isNull();
        assertThat(verdict.apply("strategy.STR-198",SESSION.plusSeconds(7000))).isNull();
        assertThat(MindOptionOutcomeGate.verdict(jdbc,f.owner(),f.room(),"strategy.STR-196",index,"TREND_UP",SESSION.plusSeconds(7000))).isNull();
    }

    @Test
    void databaseAcceptsEveryExitProfileTheCodeCanChoose(){
        String check=jdbc.sql("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname='mind_option_exit_profile_valid'")
            .query(String.class).single();
        for(var profile:List.of(MindOptionExitPolicy.LEGACY,MindOptionExitPolicy.DIRECTIONAL,MindOptionExitPolicy.RANGE,
                MindOptionExitPolicy.EXPANSION,MindOptionExitPolicy.CROSS_EXPIRY,MindOptionExitPolicy.EQUITY_OVERLAY,
                MindOptionExitPolicy.EVENT_CRUSH,MindOptionExitPolicy.LONG_PREMIUM))
            assertThat(check).contains("'"+profile.snapshot()+"'");
    }

    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired in.aitradingsystem.marketdata.MarketBoardRepository board;

    @Test
    void optionWorkerHasItsOwnSchedulerAndBoardTargetsQueryIsValid() throws Exception {
        var scheduled=CustomerMindFnoPaperAutomationService.class.getMethod("poll")
            .getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);
        var own=context.getBean(scheduled.scheduler(),org.springframework.scheduling.TaskScheduler.class);
        assertThat(own).isNotSameAs(context.getBean("taskScheduler"));
        assertThat(board.refreshTargets(java.util.Set.of("NIFTY50","NANOCAP"))).isNotNull();
    }

    @Test
    void softPauseKeepsTheRoomWorkerRunningAndJournaling(){
        var f=setup();
        assertThat(f.worker().pauseEntries(f.owner(),f.room(),true).entriesPaused()).isTrue();
        when(cycles.runOptedIn(eq(f.owner()),eq(f.room()),any(Instant.class))).thenReturn(result(f.room()));
        f.worker().poll();
        assertThat(journalCount(f.room())).isEqualTo(1);
        assertThat(f.worker().state(f.owner(),f.room()).enabled()).isTrue();
        assertThat(f.worker().pauseEntries(f.owner(),f.room(),false).entriesPaused()).isFalse();
    }

    @Test
    void validLeaseAtomicallyJournalsExactlyOneCompletedNoTradeCycle() {
        var f=setup();
        when(cycles.runOptedIn(eq(f.owner()),eq(f.room()),any(Instant.class))).thenReturn(result(f.room()));
        f.worker().poll();
        assertThat(journalCount(f.room())).isEqualTo(1);
        var status=f.worker().state(f.owner(),f.room());
        assertThat(status.enabled()).isTrue();
        assertThat(status.lastStatus()).isEqualTo("NO_TRADE");
        assertThat(status.lastReason()).isEqualTo("NO_NEW_CROSSOVER");
        assertThat(jdbc.sql("""
            SELECT lease_until IS NULL FROM mind_fno_paper_automation
            WHERE room_id=:room
            """).param("room",f.room()).query(Boolean.class).single()).isTrue();
        verify(cycles,times(1)).runOptedIn(eq(f.owner()),eq(f.room()),any(Instant.class));
    }

    @Test
    void workerThatLostLeaseToNewClaimCannotOverwriteStatusOrAppendReceipt() {
        var f=setup();
        doAnswer(call->{
            // Model a second app replica reclaiming the room while cycle runs.
            jdbc.sql("""
                UPDATE mind_fno_paper_automation
                SET lease_until=NOW()+INTERVAL '180 seconds',
                    last_status='NEWER_CLAIM',last_reason='RECLAIMED'
                WHERE room_id=:room AND user_id=:owner
                """).param("room",f.room()).param("owner",f.owner()).update();
            return result(f.room());
        }).when(cycles).runOptedIn(eq(f.owner()),eq(f.room()),any(Instant.class));
        f.worker().poll();
        assertThat(journalCount(f.room())).isZero();
        var state=f.worker().state(f.owner(),f.room());
        assertThat(state.enabled()).isTrue();
        assertThat(state.lastStatus()).isEqualTo("NEWER_CLAIM");
        assertThat(state.lastReason()).isEqualTo("RECLAIMED");
        assertThat(jdbc.sql("""
            SELECT lease_until > NOW() FROM mind_fno_paper_automation
            WHERE room_id=:room
            """).param("room",f.room()).query(Boolean.class).single()).isTrue();
    }

    @Test
    void operatorDisablesDuringCycleOldWorkerCannotReEnableOrJournal() {
        var f=setup();
        doAnswer(call->{
            assertThat(f.worker().setEnabled(f.owner(),f.room(),false).enabled())
                .isFalse();
            return result(f.room());
        }).when(cycles).runOptedIn(eq(f.owner()),eq(f.room()),any(Instant.class));
        f.worker().poll();
        assertThat(journalCount(f.room())).isZero();
        assertThat(f.worker().state(f.owner(),f.room()).enabled()).isFalse();
    }

    @Test
    void invalidJournalEventRollsBackStateAndDisarmsWorker() {
        var f=setup();
        when(cycles.runOptedIn(eq(f.owner()),eq(f.room()),any(Instant.class))).thenReturn(
            new CustomerMindFnoPaperCycleService.CycleResult(
                "mind.fno-paper-cycle.v1",SESSION,f.room(),
                "NO_TRADE","BAD_EVENT","BROKER",
                null,null,null,null,null,null,null,false));
        // The event CHECK constraint rejects the INSERT. Its CTE UPDATE
        // must roll back, and the catch path disables only this exact claim.
        f.worker().poll();
        assertThat(journalCount(f.room())).isZero();
        var state=f.worker().state(f.owner(),f.room());
        assertThat(state.enabled()).isFalse();
        assertThat(state.lastStatus()).isEqualTo("UNKNOWN");
        assertThat(state.lastReason()).isEqualTo("CYCLE_JOURNAL_FAILED");
    }

    @Test
    void operatorReEnableDuringOldCycleCannotAcceptOldResult() {
        var f=setup();
        doAnswer(call->{
            assertThat(f.worker().setEnabled(f.owner(),f.room(),false).enabled())
                .isFalse();
            assertThat(f.worker().setEnabled(f.owner(),f.room(),true).enabled())
                .isTrue();
            return result(f.room());
        }).when(cycles).runOptedIn(eq(f.owner()),eq(f.room()),any(Instant.class));
        f.worker().poll();
        assertThat(journalCount(f.room())).isZero();
        var state=f.worker().state(f.owner(),f.room());
        assertThat(state.enabled()).isTrue();
        assertThat(state.lastStatus()).isNull();
        assertThat(state.lastReason()).isNull();
    }

    @Test
    void unknownCycleOutcomeStopsWorkerAndJournalsUnknownOnce() {
        var f=setup();
        when(cycles.runOptedIn(eq(f.owner()),eq(f.room()),any(Instant.class)))
            .thenThrow(new IllegalStateException("simulated unknown outcome"));
        f.worker().poll();
        assertThat(journalCount(f.room())).isEqualTo(1);
        var state=f.worker().state(f.owner(),f.room());
        assertThat(state.enabled()).isFalse();
        assertThat(state.lastStatus()).isEqualTo("UNKNOWN");
        assertThat(state.lastReason()).isEqualTo("CYCLE_OUTCOME_UNKNOWN");
    }
}
