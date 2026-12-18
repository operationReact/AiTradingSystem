package in.aitradingsystem.mind;

import in.aitradingsystem.certification.IntradayStrategyEligibilityService;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.tradingrooms.CustomerPaperOrderService;
import in.aitradingsystem.tradingrooms.CustomerPaperWalletService;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import in.aitradingsystem.tradingrooms.MindPaperAllocationPreviewService;
import in.aitradingsystem.tradingrooms.MindPaperCashReservationService;
import in.aitradingsystem.tradingrooms.MindPaperEntryCapitalService;
import in.aitradingsystem.tradingrooms.MindOwnerCapitalRiskService;
import in.aitradingsystem.tradingrooms.MindPaperLifecycleEvidenceService;
import in.aitradingsystem.tradingrooms.CustomerPaperSharedWalletAuditService;
import in.aitradingsystem.risk.RiskPolicyConfigRepository;
import in.aitradingsystem.risk.RiskPolicySnapshot;
import in.aitradingsystem.risk.PositionSizingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual PostgreSQL wallet/order/position reconciliation. All certification and quote
 * rows below are explicitly test-only fixtures, rolled back after each test.
 */
@Transactional
class MindLivePaperBridgeIT extends AbstractPostgresIT {
    private static final Instant NOW=Instant.parse("2026-11-12T04:00:00Z");
    private static final String REV="a".repeat(40);
    @Autowired JdbcTemplate jdbc;
    @Autowired JdbcClient client;
    @Autowired InstrumentMasterService instruments;
    @Autowired MarketLastTickStore ticks;
    @Autowired MarketSessionCalendar calendar;
    @Autowired CustomerPaperWalletService wallets;
    @Autowired CustomerIdentityStore identities;
    @Autowired IntradayStrategyEligibilityService eligibility;
    @Autowired MindBrokerPreferenceService preferences;
    @Autowired RiskPolicyConfigRepository policies;

    @ParameterizedTest
    @CsvSource({"94.00,false","111.00,false","94.00,true","111.00,true"})
    void exactContractGateThenOneEntryAndProtectiveExit(String exitPrice,boolean reservedEntry){
        UUID catalogue=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO instrument_import_run(id,status,source_url,started_at,completed_at,
                accepted_count,active_count,catalogue_version)
            VALUES (?,'SUCCEEDED','mind-paper-it',now(),now(),1,1,?)
            """,catalogue,catalogue);
        jdbc.update("UPDATE instrument_catalogue_state SET active_version=? WHERE singleton_id=1",catalogue);
        Long instrument=jdbc.queryForObject("""
            INSERT INTO instrument_master(exchange_segment,exchange,symbol_token,trading_symbol,
                instrument_name,instrument_type,lot_size,tick_size,active,catalogue_version)
            VALUES ('NSE','NSE',?,'MINDIT-EQ','MIND IT','EQ',1,0.05,TRUE,?) RETURNING instrument_id
            """,Long.class,UUID.randomUUID().toString().replace("-",""),catalogue);
        String subject=UUID.randomUUID().toString();
        UUID owner=identities.provisionVerifiedIdentity("cognito","https://example.test/mind-it",subject,
                "Mind IT","mind-it-"+subject+"@example.test").id();
        UUID room=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO customer_trading_room(id,user_id,name,focus,market_scope,planned_budget_inr,
                risk_preference,mode,status)
            VALUES (?,?,'Mind IT','INTRADAY','EQUITY',20000,'BALANCED','PAPER','DRAFT')
            """,room,owner);
        wallets.activate(owner,room);wallets.setPaused(owner,room,false);
        jdbc.update("UPDATE customer_paper_account SET updated_at=? WHERE room_id=?",Timestamp.from(NOW.minusSeconds(1)),room);
        jdbc.update("UPDATE trading_execution_mode SET active_mode='PAPER',order_execution_mode='AUTOMATED' WHERE id=1");
        jdbc.update("UPDATE trading_control SET new_orders_halted=FALSE,reason=NULL WHERE id=1");
        eligibility.seedFromClassification();
        jdbc.update("""
            UPDATE intraday_strategy_eligibility SET data_readiness='READY',certification_status='CERTIFIED',
                paper_ready=TRUE,live_ready=FALSE,certification_expires_at=?
            WHERE strategy_id='strategy.STR-001'
            """,Timestamp.from(Instant.now().plusSeconds(86400*30L)));
        UUID signal=UUID.randomUUID();
        Instant bar=NOW.minusSeconds(305);
        jdbc.update("""
            INSERT INTO mind_live_research_signal(signal_id,instrument_id,catalogue_version,exchange,trading_symbol,
                strategy_id,direction,candle_interval,candle_at,evaluated_at,expires_at,reference_price,
                invalidation_price,target_price,data_provider,source_tag,source_digest,evaluator_revision)
            VALUES (?,?,?,'NSE','MINDIT-EQ','STR-001','LONG','FIVE_MINUTE',?,?,?,100,95,110,
                'UPSTOX','TEST_FIXTURE',?,?)
            """,signal,instrument,catalogue,Timestamp.from(bar),Timestamp.from(bar.plusSeconds(300)),
            Timestamp.from(bar.plusSeconds(600)),"b".repeat(64),REV);
        var rights=mock(GoldenSourceRightsRepository.class);
        when(rights.isPermitted(eq("UPSTOX"),eq("live_equity"),any(),eq(NOW))).thenReturn(true);
        Clock clock=Clock.fixed(NOW,ZoneOffset.UTC);
        var engine=new CustomerPaperOrderService(client,instruments,ticks,calendar,clock);
        int version=policies.nextVersionForUpdate();
        var policy=new RiskPolicySnapshot(UUID.randomUUID(),version,
                new BigDecimal("1"),new BigDecimal("3"),20,BigDecimal.ONE,new BigDecimal("5000"),
                new BigDecimal("90"),new BigDecimal("20"),20,5,15,true,true,true,
                new BigDecimal("0.0005"),BigDecimal.ZERO,"IT_ONLY");
        policies.insert(policy,"MM07 test policy",false,"TEST_ONLY");
        policies.activate(policy.id());
        jdbc.update("""
            INSERT INTO market_universe_member(universe_code,trading_symbol,company_name,sector,source,as_of)
            VALUES ('MM07_TEST','MINDIT-EQ','Mind IT','TEST_SECTOR','TEST_ONLY',DATE '2026-11-12')
            """);
        var allocator=new MindPaperAllocationPreviewService(new MindPaperCapitalSnapshotService(wallets,clock),
                client,instruments,policies,new PositionSizingService(),clock,ticks);
        var ownerRisk=new MindOwnerCapitalRiskService(jdbc,policies,ticks,clock);
        var capital=new MindPaperEntryCapitalService(allocator,new MindPaperCashReservationService(jdbc,clock),engine,clock,ownerRisk);
        var bridge=new MindLivePaperBridge(jdbc,engine,instruments,ticks,calendar,rights,eligibility,
                preferences,clock,true,subject,owner.toString(),room.toString(),capital,reservedEntry,true);
        tick(instrument,"100.00");
        assertTrue(bridge.candidates().isEmpty());
        assertEquals("EXACT_PAPER_CONTRACT_NOT_CERTIFIED",bridge.enter(signal).state());
        // Owner PAPER opt-out: the same uncertified live signal becomes a candidate (no side effects here).
        var uncertified=new MindLivePaperBridge(jdbc,engine,instruments,ticks,calendar,rights,eligibility,
                preferences,clock,true,subject,owner.toString(),room.toString(),capital,reservedEntry,false);
        assertTrue(uncertified.candidates().contains(signal));
        assertTrue(engine.orders(owner,room).isEmpty());

        // Wrong evaluator revision cannot authorize even a certified registry strategy.
        jdbc.update("""
            INSERT INTO mind_live_paper_contract(strategy_id,evaluator_revision,provider,execution_contract,
                evidence_ref,approved_by,approved_at,expires_at)
            VALUES ('strategy.STR-001',?,'UPSTOX','MIND_LONG_PAPER_V1','IT_ONLY','TEST_ONLY',?,?)
            ""","c".repeat(40),Timestamp.from(NOW.minusSeconds(60)),Timestamp.from(NOW.plusSeconds(600)));
        assertEquals("EXACT_PAPER_CONTRACT_NOT_CERTIFIED",bridge.enter(signal).state());
        jdbc.update("UPDATE mind_live_paper_contract SET evaluator_revision=? WHERE strategy_id='strategy.STR-001' AND evaluator_revision=?",
                REV,"c".repeat(40));
        assertEquals(java.util.List.of(signal),bridge.candidates());
        if(reservedEntry){
            assertEquals("PORTFOLIO_OR_RESERVATION_BLOCKED",bridge.enter(signal).state());
            assertTrue(engine.orders(owner,room).isEmpty());
            assertEquals(0L,wallets.get(owner,room).reservedCashPaise());
            // Explicit test-only approval, stamped at the fixture's historical clock.
            ownerRisk.approve(owner,new MindOwnerCapitalRiskService.ApprovalRequest(policy.id(),version,
                    2_000_000L,new BigDecimal("30"),"APPROVE EXACT PAPER CAPITAL POLICY"));
            jdbc.update("UPDATE mind_owner_paper_capital_policy SET approved_at=? WHERE owner_id=?",
                    Timestamp.from(NOW.minusSeconds(60)),owner);
        }
        var entry=bridge.enter(signal);
        assertEquals("ENTRY_FILLED",entry.state());
        assertNotNull(entry.orderId());
        assertEquals(0L,wallets.get(owner,room).reservedCashPaise());
        if(reservedEntry)assertEquals(entry.orderId(),jdbc.queryForObject("""
            SELECT consumed_order_id FROM mind_paper_cash_reservation WHERE user_id=? AND room_id=? AND request_id=? AND release_reason='CONSUMED'
            """,UUID.class,owner,room,signal));
        assertTrue(new CustomerPaperSharedWalletAuditService(client).inspect(owner,room).cashAndRealizedPnlReconciled());
        assertEquals("ALREADY_PROCESSED",bridge.enter(signal).state());
        assertEquals(1,engine.orders(owner,room).size());
        assertEquals(1,engine.positions(owner,room).size());
        var lifecycle=new MindPaperLifecycleEvidenceService(jdbc,new CustomerPaperSharedWalletAuditService(client),clock);
        var openEvidence=lifecycle.inspect(owner,room,10);
        assertEquals(1L,openEvidence.openTrades());
        assertEquals(0L,openEvidence.closedTrades());
        assertTrue(openEvidence.walletCashAndPnlMatched());
        assertTrue(openEvidence.receipts().getFirst().blockers().isEmpty());
        assertEquals("HOLD",bridge.exit(signal).state());

        // Certificate revocation prevents new entries, not protective exits.
        jdbc.update("UPDATE mind_live_paper_contract SET revoked_at=? WHERE strategy_id='strategy.STR-001' AND evaluator_revision=?",
                Timestamp.from(NOW),REV);
        if(reservedEntry)ownerRisk.revoke(owner);
        // Entry-only halt must stop new trades but permit the protective sale.
        jdbc.update("UPDATE trading_control SET new_orders_halted=TRUE WHERE id=1");
        jdbc.update("UPDATE trading_execution_mode SET order_execution_mode='MANUAL' WHERE id=1");
        assertEquals("AUTOMATION_OR_ROOM_DISABLED",bridge.enter(signal).state());
        tick(instrument,exitPrice);
        var exit=bridge.exit(signal);
        boolean stop=new BigDecimal(exitPrice).compareTo(new BigDecimal("95"))<=0;
        assertEquals(stop?"STOP_LOSS":"TARGET",exit.state());
        assertNotNull(exit.orderId());
        assertEquals("NO_OPEN_TRADE",bridge.exit(signal).state());
        assertTrue(bridge.openTrades().isEmpty());
        assertTrue(engine.positions(owner,room).isEmpty());
        assertEquals(2,engine.orders(owner,room).size());
        long realized=wallets.get(owner,room).realizedPnlPaise();
        assertTrue(stop?realized<0:realized>0);
        assertEquals(2_000_000L+realized,wallets.get(owner,room).availableCashPaise());
        assertTrue(new CustomerPaperSharedWalletAuditService(client).inspect(owner,room).cashAndRealizedPnlReconciled());
        var closedEvidence=lifecycle.inspect(owner,room,10);
        assertEquals(1L,closedEvidence.closedTrades());
        assertEquals(0L,closedEvidence.openTrades());
        assertTrue(closedEvidence.walletCashAndPnlMatched());
        assertFalse(closedEvidence.liveMoney());
        var recorded=closedEvidence.receipts().getFirst();
        assertEquals(realized,recorded.realizedPnlPaise().longValue());
        assertEquals(recorded.expectedSimulatorFeesPaise(),recorded.simulatedFeesPaise());
        assertTrue(recorded.blockers().isEmpty());
        // MM09 uses the actual versioned private PAPER receipts, not research
        // outcome estimates. A different owner must not see this trade.
        // Simulator receipts use the database creation timestamp, not the
        // fixture's historical market clock. Preserve the causal cutoff.
        assertTrue(new MindAdaptiveOutcomeService(jdbc,clock).inspect(owner).privatePaper().isEmpty());
        Instant receiptAt=recorded.exitAt();
        var adaptive=new MindAdaptiveOutcomeService(jdbc,Clock.fixed(receiptAt.plusSeconds(1),ZoneOffset.UTC));
        var report=adaptive.inspect(owner);
        assertFalse(report.promotionAuthorized());
        assertFalse(report.orderDispatchAuthorized());
        assertEquals(1,report.privatePaper().size());
        var outcome=report.privatePaper().getFirst();
        assertEquals("STR-001",outcome.strategy());
        assertEquals(REV,outcome.evaluatorRevision());
        assertEquals("UPSTOX",outcome.provider());
        assertEquals(1L,outcome.closedTrades());
        assertEquals(1L,outcome.matchedReceipts());
        assertEquals(realized,outcome.realizedPnlPaise().longValue());
        assertEquals(recorded.simulatedFeesPaise(),outcome.feesPaise());
        assertNotNull(outcome.meanNetBps());
        assertTrue(adaptive.inspect(UUID.randomUUID()).privatePaper().isEmpty());
        assertEquals(exit.orderId(),jdbc.queryForObject("""
            SELECT exit_order_id FROM mind_live_paper_trade WHERE user_id=? AND room_id=? AND signal_id=?
            """,UUID.class,owner,room,signal));
    }

    private void tick(long instrument,String price){
        jdbc.update("""
            INSERT INTO market_last_tick(instrument_id,session_date,ltp,exchange_at,updated_at)
            VALUES (?,DATE '2026-11-12',?,?,now())
            ON CONFLICT(instrument_id) DO UPDATE SET ltp=EXCLUDED.ltp,exchange_at=EXCLUDED.exchange_at
            """,instrument,new BigDecimal(price),Timestamp.from(NOW.minusSeconds(1)));
    }
}
