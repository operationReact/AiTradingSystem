package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.UserAccountStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Offline real-Postgres E2E of the STR-181 Mind decision -> virtual F&O
 * order -> wallet / independent book reconciliation -> exit -> deduplication.
 *
 * Provider contract and V3 ticks are fixed, explicit test doubles, NOT
 * historical source evidence or an observed NSE session. This tests only
 * virtual money and does not connect to any broker order transport.
 */
class CustomerMindFnoPaperCycleLedgerIT extends AbstractPostgresIT {
    private static final Instant NOW=Instant.parse("2026-11-16T04:00:00Z");
    private static final Instant PREVIOUS_CLOSE=Instant.parse("2026-11-13T10:00:00Z");
    private static final LocalDate EXPIRY=LocalDate.of(2026,11,17);
    private static final String CONTRACT="NSE_FO|61001";
    private static final String UNDERLYING="NSE_INDEX|Nifty 50";
    private static final long INITIAL=10_000_000L; // virtual paise only

    @Autowired JdbcClient jdbc;
    @Autowired UserAccountStore users;
    @Autowired CustomerPaperWalletService wallets;
    @Autowired MarketSessionCalendar calendar;
    @Autowired PlatformTransactionManager txManager;

    private <T> T tx(java.util.function.Supplier<T> call) {
        return new TransactionTemplate(txManager).execute(status -> call.get());
    }

    private UUID fundedRoom() {
        UUID suffix=UUID.randomUUID();
        UUID owner=users.createUser("mind-fno-ledger-"+suffix,
            "Mind PAPER fixture","mind-fno-ledger-"+suffix+"@example.test",
            "test:customer").id();
        jdbc.sql("UPDATE app_user SET role='CUSTOMER' WHERE id=:id")
            .param("id",owner).update();
        UUID room=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO customer_trading_room
              (id,user_id,name,focus,planned_budget_inr,risk_preference,
               mode,market_scope,status)
            VALUES (:id,:owner,:name,'INTRADAY',100000,'BALANCED',
                    'PAPER','FNO','DRAFT')
            """).param("id",room).param("owner",owner)
            .param("name","Mind FNO ledger acceptance "+suffix).update();
        wallets.activate(owner,room);
        wallets.setPaused(owner,room,false);
        assertThat(wallets.get(owner,room).initialCashPaise()).isEqualTo(INITIAL);
        return room;
    }

    private static void quote(UpstoxFnoV3LiveFeedService live,
                              String bid,String ask) {
        when(live.eligiblePaperQuote(CONTRACT)).thenReturn(java.util.Optional.of(
            new UpstoxFnoV3LiveFeedService.PaperQuote(CONTRACT,
                new BigDecimal(bid),new BigDecimal(ask),
                NOW.minusSeconds(2),NOW.minusSeconds(1))));
    }

    @Test
    void realVirtualLedgerSupportsExactlyOneEntryExitAndNoSecondEntryForSameSignal() {
        UUID room=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",room).query(UUID.class).single();

        var source=mock(UpstoxAnalyticsSource.class);
        var feed=mock(UpstoxFnoV3LiveFeedService.class);
        when(source.enabled()).thenReturn(true);
        when(source.currentFnoOptionContracts(UNDERLYING,EXPIRY)).thenReturn(List.of(
            new UpstoxAnalyticsSource.FnoOptionContract(UNDERLYING,CONTRACT,
                EXPIRY,new BigDecimal("26000"),"CE",65,new BigDecimal(".05"),
                "NIFTY TEST LONG CE")));
        quote(feed,"99.00","100.00");

        var orderEngine=new CustomerPaperFnoOrderService(jdbc,source,feed,
            calendar,Clock.fixed(NOW,ZoneOffset.UTC),true,true);
        var recon=new CustomerPaperFnoReconciliationService(jdbc);
        var walletAudit=new CustomerPaperSharedWalletAuditService(jdbc);
        var research=mock(CustomerMindFnoResearchController.class);
        var capabilities=mock(CustomerPaperFnoCapabilityController.class);
        when(capabilities.internalCapability(owner,room)).thenReturn(
            new CustomerPaperFnoCapabilityController.Capability(
                "SOURCE_CHECK_REQUIRED",true,true,false,List.of()));

        var candidate=mock(CustomerMindFnoResearchController.FnoResearch.class);
        when(candidate.status()).thenReturn("RESEARCH_CANDIDATE");
        when(candidate.strategyId()).thenReturn("strategy.STR-181");
        when(candidate.signal()).thenReturn("BUY_CALL_RESEARCH");
        when(candidate.quoteSource()).thenReturn("UPSTOX_V3_EXCHANGE_TIMED");
        when(candidate.exchangeAt()).thenReturn(NOW.minusSeconds(2));
        when(candidate.observedAt()).thenReturn(NOW.minusSeconds(1));
        when(candidate.latestCompletedCloseAt()).thenReturn(PREVIOUS_CLOSE);
        when(candidate.ask()).thenReturn(new BigDecimal("100"));
        when(candidate.bid()).thenReturn(new BigDecimal("99"));
        when(candidate.lotSize()).thenReturn(65);
        when(candidate.instrumentKey()).thenReturn(CONTRACT);
        when(candidate.expiry()).thenReturn(EXPIRY);
        when(research.inspectForOwnedPaperWorker()).thenReturn(candidate);

        var cycle=new CustomerMindFnoPaperCycleService(research,orderEngine,
            wallets,capabilities,recon,walletAudit,feed,jdbc,
            Clock.fixed(NOW,ZoneOffset.UTC));

        var entered=tx(()->cycle.runOptedIn(owner,room));
        assertThat(entered.status()).isEqualTo("FILLED_RECONCILED");
        assertThat(entered.action()).isEqualTo("ENTER");
        assertThat(entered.strategyId()).isEqualTo("strategy.STR-181");
        assertThat(entered.fillId()).isNotNull();
        assertThat(entered.liveMoney()).isFalse();
        assertThat(recon.inspect(owner,room).status()).isEqualTo("BOOKKEEPING_MATCHED");
        assertThat(walletAudit.inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
        assertThat(orderEngine.orders(owner,room)).hasSize(1);
        assertThat(orderEngine.positions(owner,room)).hasSize(1);

        // The same completed-bar candidate cannot create a second position.
        var holding=tx(()->cycle.runOptedIn(owner,room));
        assertThat(holding.action()).isEqualTo("NONE");
        assertThat(holding.status()).isEqualTo("HOLD");
        assertThat(orderEngine.orders(owner,room)).hasSize(1);

        // A new fresh, exchange-time-attributed bid triggers a long-option
        // take-profit exit. Sell is virtual and uses the bid, not the ask.
        quote(feed,"120.00","121.00");
        var exited=tx(()->cycle.runOptedIn(owner,room));
        assertThat(exited.status()).isEqualTo("FILLED_RECONCILED");
        assertThat(exited.action()).isEqualTo("EXIT");
        assertThat(exited.realizedPnlDeltaPaise()).isPositive();
        assertThat(exited.liveMoney()).isFalse();
        assertThat(orderEngine.positions(owner,room)).isEmpty();
        assertThat(orderEngine.orders(owner,room)).hasSize(2);
        assertThat(recon.inspect(owner,room).completedRoundTrips()).isEqualTo(1);
        assertThat(walletAudit.inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();

        // Once closed, the old EMA crossover cannot open the same option again.
        var replay=tx(()->cycle.runOptedIn(owner,room));
        assertThat(replay.status()).isEqualTo("NO_TRADE");
        assertThat(replay.reasonCode()).isEqualTo("MIND_FNO_SIGNAL_ALREADY_TRADED");
        assertThat(replay.action()).isEqualTo("NONE");
        assertThat(orderEngine.orders(owner,room)).hasSize(2);
        assertThat(wallets.get(owner,room).realizedPnlPaise()).isPositive();
        verify(source,atLeastOnce()).currentFnoOptionContracts(UNDERLYING,EXPIRY);
    }

    @Test
    void longPutMindSignalUsesVirtualBuyThenStopLossExitWithLedgerReconciliation() {
        UUID room=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",room).query(UUID.class).single();

        var source=mock(UpstoxAnalyticsSource.class);
        var feed=mock(UpstoxFnoV3LiveFeedService.class);
        when(source.enabled()).thenReturn(true);
        when(source.currentFnoOptionContracts(UNDERLYING,EXPIRY)).thenReturn(List.of(
            new UpstoxAnalyticsSource.FnoOptionContract(UNDERLYING,CONTRACT,
                EXPIRY,new BigDecimal("26000"),"PE",65,new BigDecimal(".05"),
                "NIFTY TEST LONG PE")));
        quote(feed,"99.00","100.00");

        var orderEngine=new CustomerPaperFnoOrderService(jdbc,source,feed,
            calendar,Clock.fixed(NOW,ZoneOffset.UTC),true,true);
        var recon=new CustomerPaperFnoReconciliationService(jdbc);
        var walletAudit=new CustomerPaperSharedWalletAuditService(jdbc);
        var research=mock(CustomerMindFnoResearchController.class);
        var capabilities=mock(CustomerPaperFnoCapabilityController.class);
        when(capabilities.internalCapability(owner,room)).thenReturn(
            new CustomerPaperFnoCapabilityController.Capability(
                "SOURCE_CHECK_REQUIRED",true,true,false,List.of()));
        var candidate=mock(CustomerMindFnoResearchController.FnoResearch.class);
        when(candidate.status()).thenReturn("RESEARCH_CANDIDATE");
        when(candidate.strategyId()).thenReturn("strategy.STR-182");
        when(candidate.signal()).thenReturn("BUY_PUT_RESEARCH");
        when(candidate.quoteSource()).thenReturn("UPSTOX_V3_EXCHANGE_TIMED");
        when(candidate.exchangeAt()).thenReturn(NOW.minusSeconds(2));
        when(candidate.observedAt()).thenReturn(NOW.minusSeconds(1));
        when(candidate.latestCompletedCloseAt()).thenReturn(PREVIOUS_CLOSE);
        when(candidate.ask()).thenReturn(new BigDecimal("100"));
        when(candidate.bid()).thenReturn(new BigDecimal("99"));
        when(candidate.lotSize()).thenReturn(65);
        when(candidate.instrumentKey()).thenReturn(CONTRACT);
        when(candidate.expiry()).thenReturn(EXPIRY);
        when(research.inspectForOwnedPaperWorker()).thenReturn(candidate);
        var cycle=new CustomerMindFnoPaperCycleService(research,orderEngine,
            wallets,capabilities,recon,walletAudit,feed,jdbc,
            Clock.fixed(NOW,ZoneOffset.UTC));

        var worker=new CustomerMindFnoPaperAutomationService(jdbc,capabilities,cycle,
            Clock.fixed(NOW,ZoneOffset.UTC),calendar);
        assertThat(worker.setEnabled(owner,room,true).enabled()).isTrue();
        tx(()->{ worker.poll(); return null; });
        var entered=worker.history(owner,room).getFirst();
        assertThat(entered.status()).isEqualTo("FILLED_RECONCILED");
        assertThat(entered.action()).isEqualTo("ENTER");
        assertThat(entered.strategyId()).isEqualTo("strategy.STR-182");
        assertThat(entered.liveMoney()).isFalse();
        var entries=orderEngine.orders(owner,room);
        assertThat(entries).hasSize(1);
        assertThat(entries.getFirst().optionType()).isEqualTo("PE");
        assertThat(entries.getFirst().side()).isEqualTo("BUY");
        assertThat(entries.getFirst().quantity()).isEqualTo(65);
        assertThat(walletAudit.inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();

        // A falling fresh provider bid puts the option below the virtual -8%
        // stop; the order service must SELL only the already-owned long put.
        wallets.setPaused(owner,room,true);
        quote(feed,"90.00","91.00");
        org.assertj.core.api.Assertions.assertThatThrownBy(()->tx(()->orderEngine.submit(
            owner,room,"manual_paused_sell",CONTRACT,EXPIRY,"SELL",1,new BigDecimal("90"))))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("PAPER Room paused");
        String entryKey=jdbc.sql("""
            SELECT idempotency_key FROM customer_paper_fno_order WHERE id=:id
            """).param("id",entered.fillId()).query(String.class).single();
        String exitKey=CustomerMindFnoPaperCycleService.exitKey(room,entryKey);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->tx(()->orderEngine.submitPausedManagedExit(
            owner,room,exitKey,CONTRACT,EXPIRY,new BigDecimal("90"),entryKey,NOW)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("current lease");
        assertThat(orderEngine.orders(owner,room)).hasSize(1);
        Instant currentLease=jdbc.sql("""
            UPDATE mind_fno_paper_automation SET lease_until=NOW()+INTERVAL '60 seconds'
            WHERE room_id=:room RETURNING lease_until
            """).param("room",room).query((rs,n)->rs.getTimestamp(1).toInstant()).single();
        // An exact owned long with a real fill but without a reconciled ENTER
        // receipt must not authorize a paused-wallet exit.
        jdbc.sql("UPDATE mind_fno_paper_cycle_event SET status='FILLED_AUDIT_UNKNOWN' WHERE fill_id=:fill")
            .param("fill",entered.fillId()).update();
        org.assertj.core.api.Assertions.assertThatThrownBy(()->tx(()->orderEngine.submitPausedManagedExit(
            owner,room,exitKey,CONTRACT,EXPIRY,new BigDecimal("90"),entryKey,currentLease)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("reconciled entry");
        jdbc.sql("UPDATE mind_fno_paper_cycle_event SET status='FILLED_RECONCILED' WHERE fill_id=:fill")
            .param("fill",entered.fillId()).update();
        // Explicitly stopping the worker remains a hard automation stop.
        assertThat(worker.setEnabled(owner,room,false).enabled()).isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(()->tx(()->orderEngine.submitPausedManagedExit(
            owner,room,exitKey,CONTRACT,EXPIRY,new BigDecimal("90"),entryKey,currentLease)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("current lease");
        assertThat(orderEngine.orders(owner,room)).hasSize(1);
        assertThat(worker.setEnabled(owner,room,true).enabled()).isTrue();
        tx(()->{ worker.poll(); return null; });
        var exit=worker.history(owner,room).getFirst();
        assertThat(exit.status()).isEqualTo("FILLED_RECONCILED");
        assertThat(exit.action()).isEqualTo("EXIT");
        assertThat(exit.realizedPnlDeltaPaise()).isNegative();
        assertThat(exit.liveMoney()).isFalse();
        assertThat(orderEngine.positions(owner,room)).isEmpty();
        assertThat(orderEngine.orders(owner,room)).hasSize(2);
        assertThat(orderEngine.orders(owner,room).stream()
            .filter(fill->"SELL".equals(fill.side()) && "PE".equals(fill.optionType()))
            .count()).isEqualTo(1L);
        assertThat(recon.inspect(owner,room).completedRoundTrips()).isEqualTo(1);
        assertThat(recon.inspect(owner,room).status()).isEqualTo("BOOKKEEPING_MATCHED");
        assertThat(walletAudit.inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
        assertThat(wallets.get(owner,room).realizedPnlPaise()).isNegative();

        assertThat(wallets.get(owner,room).halted()).isTrue();
        var paused=tx(()->cycle.runOptedIn(owner,room,NOW.plusSeconds(60)));
        assertThat(paused.reasonCode()).isEqualTo("PAPER_WALLET_PAUSED");
        assertThat(orderEngine.orders(owner,room)).hasSize(2);
        wallets.setPaused(owner,room,false);
        var replay=tx(()->cycle.runOptedIn(owner,room));
        assertThat(replay.reasonCode()).isEqualTo("MIND_FNO_SIGNAL_ALREADY_TRADED");
        assertThat(replay.action()).isEqualTo("NONE");
        assertThat(orderEngine.orders(owner,room)).hasSize(2);
        verify(source,atLeastOnce()).currentFnoOptionContracts(UNDERLYING,EXPIRY);
    }

    @Test
    void openBasketIsMarkedFromLiveQuotesWithoutAnyLedgerMutation() {
        UUID room=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",room).query(UUID.class).single();
        UUID basket=UUID.randomUUID();
        var at=java.sql.Timestamp.from(NOW);
        LocalDate expiry=LocalDate.of(2026,12,24);
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,
                locked_paise,entry_flow_paise,entry_fees_paise,created_at,entry_regime)
            VALUES(:id,:room,:owner,'strategy.STR-181',:at,:expiry,10010,-10000,5,:at,'TREND_UP')
            """).param("id",basket).param("room",room).param("owner",owner).param("at",at).param("expiry",expiry).update();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,signed_quantity,entry_price,
                entry_exchange_at,entry_observed_at,expiry)
            VALUES(:id,'NSE_FO|MARKCE','CE',100,10,10,:at,:at,:expiry)
            """).param("id",basket).param("at",at).param("expiry",expiry).update();
        var live=mock(UpstoxFnoV3LiveFeedService.class);
        when(live.eligiblePaperQuote("NSE_FO|MARKCE")).thenReturn(java.util.Optional.of(
            new UpstoxFnoV3LiveFeedService.PaperQuote("NSE_FO|MARKCE",new BigDecimal("12"),new BigDecimal("12.5"),NOW,NOW)));
        var service=new MindOptionBasketService(jdbc,mock(CustomerFnoDiscoveryController.class),live,calendar,
            mock(CustomerMindFnoResearchController.class),Clock.fixed(NOW,ZoneOffset.UTC),false);
        long cashBefore=wallets.get(owner,room).availableCashPaise();
        var open=service.openBaskets(owner,room);
        assertThat(open).singleElement().satisfies(b->{
            assertThat(b.markStatus()).isEqualTo("MARKED_TO_EXECUTABLE_QUOTES");
            // Entry -10000-5; close sells 10 at Rs 12 (+12000) less the 6-paise virtual fee.
            assertThat(b.unrealizedPaise()).isEqualTo(-10005L+12000L-6L);
            assertThat(b.entryRegime()).isEqualTo("TREND_UP");
            assertThat(b.liveMoney()).isFalse();
        });
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(cashBefore);
        when(live.eligiblePaperQuote("NSE_FO|MARKCE")).thenReturn(java.util.Optional.empty());
        assertThat(service.openBaskets(owner,room).getFirst().unrealizedPaise()).isNull();
    }

    @Test
    void operatorEventAttestationIsIdempotentAndRefusesConflicts() {
        var clock=Clock.fixed(NOW,ZoneOffset.UTC);
        var controller=new MindOptionEventController(jdbc,clock);
        var auth=mock(org.springframework.security.core.Authentication.class);
        when(auth.getName()).thenReturn("test-operator");
        LocalDate day=NOW.atZone(java.time.ZoneId.of("Asia/Kolkata")).toLocalDate().plusDays(2);
        var input=new MindOptionEventController.Input(day,null,"RBI_POLICY",null,"RBI policy decision","https://www.rbi.org.in/policy");
        var first=controller.attest(input,auth);
        assertThat(first.status()).isEqualTo("RECORDED");
        assertThat(controller.attest(input,auth)).isEqualTo(new MindOptionEventController.Receipt(first.id(),"ALREADY_RECORDED"));
        assertThatThrownBy(()->controller.attest(new MindOptionEventController.Input(day,null,"RBI_POLICY",null,"Different title",
            "https://www.rbi.org.in/policy"),auth)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(controller.upcoming(7)).anySatisfy(e->assertThat(e.id()).isEqualTo(first.id()));
        assertThat(MindOptionEventGate.blocking("strategy.STR-195","NSE_INDEX|Nifty 50",day.minusDays(1),day,controller.upcoming(7))).isNotNull();
    }

    @Test
    void adjustedBasketSettlesAndReconcilesWithAdjustmentReceipts() {
        UUID room=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",room).query(UUID.class).single();
        UUID basket=UUID.randomUUID(),adjustment=UUID.randomUUID();
        Instant after=Instant.parse("2026-11-19T12:00:00Z");
        LocalDate expiry=LocalDate.of(2026,11,19);
        Instant lease=jdbc.sql("""
            INSERT INTO mind_fno_paper_automation(room_id,user_id,enabled,lease_until)
            VALUES(:room,:owner,TRUE,NOW()+INTERVAL '90 seconds') RETURNING lease_until
            """).param("room",room).param("owner",owner)
            .query((rs,i)->rs.getTimestamp(1).toInstant()).single();
        var at=java.sql.Timestamp.from(NOW);
        // Long straddle: +10 CE100 and +10 PE100 at Rs 10, entry flow -Rs 200, legacy entry fees 10 paise.
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,
                locked_paise,entry_flow_paise,entry_fees_paise,created_at)
            VALUES(:id,:room,:owner,'strategy.STR-192',:at,:expiry,20020,-20000,10,:at)
            """).param("id",basket).param("room",room).param("owner",owner).param("at",at).param("expiry",expiry).update();
        // Gamma scalp: sell CE100 at Rs 15 (+15000), buy CE110 at Rs 8 (-8000); statutory charges 40 paise.
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket_adjustment(id,basket_id,kind,reason,decided_at,net_delta_before,net_delta_after,
              flow_paise,fees_paise,brokerage_paise,stt_paise,exchange_paise,sebi_paise,stamp_paise,gst_paise,charge_schedule,
              locked_before_paise,locked_after_paise)
            VALUES(:id,:basket,'GAMMA_SCALP','WINNING_LEG_REBALANCED_TO_ATM',:at,4.5,0.5,7000,40,20,10,6,0,0,4,'nse-index-options.2026-04-01',20020,20020)
            """).param("id",adjustment).param("basket",basket).param("at",at).update();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,signed_quantity,entry_price,
                entry_exchange_at,entry_observed_at,expiry,exit_price,exit_exchange_at,exit_observed_at,closed_by_adjustment,opened_by_adjustment)
            VALUES(:id,'NSE_FO|ADJCE100','CE',100,10,10,:at,:at,:expiry,15,:at,:at,:adj,NULL),
                  (:id,'NSE_FO|ADJPE100','PE',100,10,10,:at,:at,:expiry,NULL,NULL,NULL,NULL,NULL),
                  (:id,'NSE_FO|ADJCE110','CE',110,10,8,:at,:at,:expiry,NULL,NULL,NULL,NULL,:adj)
            """).param("id",basket).param("at",at).param("expiry",expiry).param("adj",adjustment).update();
        jdbc.sql("UPDATE mind_option_paper_basket SET adjustment_flow_paise=7000,adjustment_fees_paise=40,adjustment_count=1 WHERE id=:id")
            .param("id",basket).update();
        jdbc.sql("UPDATE customer_paper_account SET available_cash_paise=available_cash_paise-20020 WHERE room_id=:room")
            .param("room",room).update();
        var audit=new CustomerPaperSharedWalletAuditService(jdbc);
        assertThat(audit.inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
        var live=mock(UpstoxFnoV3LiveFeedService.class);
        var discovery=mock(CustomerFnoDiscoveryController.class);
        var research=mock(CustomerMindFnoResearchController.class);
        var service=new MindOptionBasketService(jdbc,discovery,live,calendar,research,
            Clock.fixed(after,ZoneOffset.UTC),false);
        var operator=new MindOptionSettlementController(jdbc,Clock.fixed(after,ZoneOffset.UTC));
        var auth=mock(org.springframework.security.core.Authentication.class);
        when(auth.getName()).thenReturn("test-operator");
        assertThat(operator.attest(new MindOptionSettlementController.Input(expiry,new BigDecimal("105"),
            "FOSett_prce_19112026.csv","b".repeat(64)),auth).status()).isEqualTo("ATTESTED");
        var result=tx(()->service.run(owner,room,lease));
        assertThat(result.reasonCode()).isEqualTo("BASKET_ATTESTED_EXPIRY_SETTLEMENT");
        // -20000 - 10 entry, +7000 - 40 adjustment, both remaining legs expire worthless at 105.
        assertThat(result.realizedPnlDeltaPaise()).isEqualTo(-13050L);
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(INITIAL-13050);
        assertThat(jdbc.sql("SELECT exit_price FROM mind_option_paper_basket_leg WHERE basket_id=:id AND instrument_key='NSE_FO|ADJCE100'")
            .param("id",basket).query(BigDecimal.class).single()).isEqualByComparingTo("15");
        assertThat(audit.inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
        var aggregation=new CustomerMindFnoPaperAutomationService(jdbc,
            mock(CustomerPaperFnoCapabilityController.class),mock(CustomerMindFnoPaperCycleService.class),
            Clock.fixed(after,ZoneOffset.UTC),calendar);
        var analytics=aggregation.analytics(owner,room);
        assertThat(analytics.strategies()).singleElement().satisfies(m->{
            assertThat(m.netPnlPaise()).isEqualTo(-13050L);
            assertThat(m.sampleStatus()).isEqualTo("EXPLORING_INSUFFICIENT_SAMPLE");
        });
        // A receipt that disagrees with the basket totals must be caught.
        jdbc.sql("UPDATE mind_option_paper_basket SET adjustment_fees_paise=41 WHERE id=:id").param("id",basket).update();
        assertThat(audit.inspect(owner,room).cashAndRealizedPnlReconciled()).isFalse();
        verifyNoInteractions(live,discovery,research);
    }

    @Test
    void expiredBasketSettlesOnceFromAttestedEvidenceWithoutAnyQuote() {
        UUID room=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",room).query(UUID.class).single();
        UUID basket=UUID.randomUUID();
        Instant after=Instant.parse("2026-11-17T12:00:00Z");
        // Distinct expiry fixture to avoid collision with other settlement receipts.
        LocalDate expiry=LocalDate.of(2026,11,17);
        Instant lease=jdbc.sql("""
            INSERT INTO mind_fno_paper_automation(room_id,user_id,enabled,lease_until)
            VALUES(:room,:owner,TRUE,NOW()+INTERVAL '90 seconds') RETURNING lease_until
            """).param("room",room).param("owner",owner)
            .query((rs,i)->rs.getTimestamp(1).toInstant()).single();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,
                locked_paise,entry_flow_paise,entry_fees_paise,created_at)
            VALUES(:id,:room,:owner,'strategy.STR-181',:at,:expiry,10010,-10000,5,:at)
            """).param("id",basket).param("room",room).param("owner",owner)
            .param("at",java.sql.Timestamp.from(NOW)).param("expiry",expiry).update();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,
                signed_quantity,entry_price,entry_exchange_at,entry_observed_at,expiry)
            VALUES(:id,:key,'CE',100,10,10,:at,:at,:expiry)
            """).param("id",basket).param("key",CONTRACT).param("at",java.sql.Timestamp.from(NOW)).param("expiry",expiry).update();
        jdbc.sql("UPDATE customer_paper_account SET available_cash_paise=available_cash_paise-10010 WHERE room_id=:room")
            .param("room",room).update();
        var live=mock(UpstoxFnoV3LiveFeedService.class);
        var discovery=mock(CustomerFnoDiscoveryController.class);
        var research=mock(CustomerMindFnoResearchController.class);
        var service=new MindOptionBasketService(jdbc,discovery,live,calendar,research,
            Clock.fixed(after,ZoneOffset.UTC),false);
        var audit=new CustomerPaperSharedWalletAuditService(jdbc);
        assertThat(audit.inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
        assertThat(tx(()->service.run(owner,room,lease)).reasonCode()).isEqualTo("BASKET_EXPIRY_SETTLEMENT_REQUIRED");
        var operator=new MindOptionSettlementController(jdbc,Clock.fixed(after,ZoneOffset.UTC));
        var auth=mock(org.springframework.security.core.Authentication.class);
        when(auth.getName()).thenReturn("test-operator");
        var evidence=new MindOptionSettlementController.Input(expiry,new BigDecimal("110"),
            "FOSett_prce_17112026.csv","a".repeat(64));
        assertThat(operator.attest(evidence,auth).status()).isEqualTo("ATTESTED");
        assertThat(operator.attest(evidence,auth).status()).isEqualTo("ALREADY_ATTESTED");
        var result=tx(()->service.run(owner,room,lease));
        assertThat(result.reasonCode()).isEqualTo("BASKET_ATTESTED_EXPIRY_SETTLEMENT");
        assertThat(result.realizedPnlDeltaPaise()).isEqualTo(-10L);
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(INITIAL-10);
        assertThat(audit.inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
        assertThat(tx(()->service.run(owner,room,lease)).action()).isEqualTo("NONE");
        var aggregation=new CustomerMindFnoPaperAutomationService(jdbc,
            mock(CustomerPaperFnoCapabilityController.class),mock(CustomerMindFnoPaperCycleService.class),
            Clock.fixed(after,ZoneOffset.UTC),calendar);
        assertThat(aggregation.performance(owner,room)).containsExactly(
            new CustomerMindFnoPaperAutomationService.StrategyPerformance("strategy.STR-181",0,1,0,1,-10,10,false));
        verifyNoInteractions(live,discovery,research);
    }

    @Test
    void uncoveredLossBeyondVirtualCashRecordsDebtAndHaltsWithoutLosingExit() {
        verifyUncoveredLoss(false);
    }

    @Test
    void managedPositionalLossUsesSimulationCreditWithoutHaltingOrHidingLoss() {
        verifyUncoveredLoss(true);
    }

    private void verifyUncoveredLoss(boolean managed) {
        UUID room=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",room).query(UUID.class).single();
        UUID basket=UUID.randomUUID();
        if(managed)jdbc.sql("UPDATE customer_trading_room SET mind_engine='OPTIONS_POSITIONAL',focus='SWING' WHERE id=:room")
            .param("room",room).update();
        var expiry=managed?LocalDate.of(2026,11,26):LocalDate.of(2026,11,24);
        var after=managed?Instant.parse("2026-11-26T12:00:00Z"):Instant.parse("2026-11-24T12:00:00Z");
        Instant lease=jdbc.sql("""
            INSERT INTO mind_fno_paper_automation(room_id,user_id,enabled,lease_until)
            VALUES(:room,:owner,TRUE,NOW()+INTERVAL '90 seconds') RETURNING lease_until
            """).param("room",room).param("owner",owner).query((rs,i)->rs.getTimestamp(1).toInstant()).single();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,
                locked_paise,entry_flow_paise,entry_fees_paise,created_at,margin_required_paise,margin_observed_at)
            VALUES(:id,:room,:owner,'strategy.STR-194',:at,:expiry,1000000,130000,66,:at,800000,:at)
            """).param("id",basket).param("room",room).param("owner",owner)
            .param("at",java.sql.Timestamp.from(NOW)).param("expiry",expiry).update();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,
                signed_quantity,entry_price,entry_exchange_at,entry_observed_at,expiry)
            VALUES(:id,:key,'CE',100,-65,10,:at,:at,:expiry),
                  (:id,'NSE_FO|876','PE',100,-65,10,:at,:at,:expiry)
            """).param("id",basket).param("key",CONTRACT).param("at",java.sql.Timestamp.from(NOW)).param("expiry",expiry).update();
        jdbc.sql("UPDATE customer_paper_account SET available_cash_paise=available_cash_paise-1000000 WHERE room_id=:room")
            .param("room",room).update();
        var operator=new MindOptionSettlementController(jdbc,Clock.fixed(after,ZoneOffset.UTC));
        var auth=mock(org.springframework.security.core.Authentication.class);
        when(auth.getName()).thenReturn("test-operator");
        operator.attest(new MindOptionSettlementController.Input(expiry,new BigDecimal("30000"),
            managed?"FOSett_prce_26112026.csv":"FOSett_prce_24112026.csv","b".repeat(64)),auth);
        var live=mock(UpstoxFnoV3LiveFeedService.class);
        var service=new MindOptionBasketService(jdbc,mock(CustomerFnoDiscoveryController.class),live,calendar,
            mock(CustomerMindFnoResearchController.class),Clock.fixed(after,ZoneOffset.UTC),false);
        var result=tx(()->service.run(owner,room,lease));
        var wallet=wallets.get(owner,room);
        assertThat(result.action()).isEqualTo("EXIT");
        assertThat(wallet.availableCashPaise()).isZero();
        assertThat(wallet.realizedPnlPaise()).isEqualTo(result.realizedPnlDeltaPaise());
        assertThat(wallet.realizedPnlPaise()).isLessThan(-INITIAL);
        if(managed){
            assertThat(wallet.optionDebtPaise()).isZero();
            assertThat(wallet.halted()).isFalse();
            long credit=jdbc.sql("SELECT COALESCE(SUM(amount_paise),0)::bigint FROM mind_paper_simulation_credit WHERE room_id=:room")
                .param("room",room).query(Long.class).single();
            assertThat(credit).isEqualTo(-INITIAL-wallet.realizedPnlPaise());
        }else{
            assertThat(result.reasonCode()).isEqualTo("BASKET_EXIT_VIRTUAL_DEBT");
            assertThat(wallet.optionDebtPaise()).isPositive();
            assertThat(wallet.halted()).isTrue();
            assertThat(wallet.optionDebtPaise()).isEqualTo(-INITIAL-wallet.realizedPnlPaise());
            assertThatThrownBy(()->wallets.setPaused(owner,room,false))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        }
        assertThat(new CustomerPaperSharedWalletAuditService(jdbc).inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
        verifyNoInteractions(live);
    }

    @Test
    void crossExpiryUsesEachIndependentSettlementRatherThanNearPriceForBothLegs(){
        UUID room=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",room).query(UUID.class).single();
        UUID basket=UUID.randomUUID();
        var near=LocalDate.of(2026,11,25);var far=LocalDate.of(2026,12,1);
        var after=Instant.parse("2026-12-01T12:00:00Z");
        Instant lease=jdbc.sql("""
            INSERT INTO mind_fno_paper_automation(room_id,user_id,enabled,lease_until)
            VALUES(:room,:owner,TRUE,NOW()+INTERVAL '90 seconds') RETURNING lease_until
            """).param("room",room).param("owner",owner).query((rs,i)->rs.getTimestamp(1).toInstant()).single();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,
                locked_paise,entry_flow_paise,entry_fees_paise,created_at,margin_required_paise,margin_observed_at)
            VALUES(:id,:room,:owner,'strategy.STR-199',:at,:expiry,100000,-10000,15,:at,80000,:at)
            """).param("id",basket).param("room",room).param("owner",owner)
            .param("at",java.sql.Timestamp.from(NOW)).param("expiry",near).update();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,
                signed_quantity,entry_price,entry_exchange_at,entry_observed_at,expiry)
            VALUES(:id,'NSE_FO|901','CE',100,-10,10,:at,:at,:near),
                  (:id,'NSE_FO|902','CE',100,10,20,:at,:at,:far)
            """).param("id",basket).param("at",java.sql.Timestamp.from(NOW)).param("near",near).param("far",far).update();
        jdbc.sql("UPDATE customer_paper_account SET available_cash_paise=available_cash_paise-100000 WHERE room_id=:room")
            .param("room",room).update();
        var operator=new MindOptionSettlementController(jdbc,Clock.fixed(after,ZoneOffset.UTC));
        var auth=mock(org.springframework.security.core.Authentication.class);
        when(auth.getName()).thenReturn("test-operator");
        operator.attest(new MindOptionSettlementController.Input(near,new BigDecimal("110"),"FOSett_prce_25112026.csv","c".repeat(64)),auth);
        var live=mock(UpstoxFnoV3LiveFeedService.class);
        var service=new MindOptionBasketService(jdbc,mock(CustomerFnoDiscoveryController.class),live,calendar,
            mock(CustomerMindFnoResearchController.class),Clock.fixed(after,ZoneOffset.UTC),false);
        assertThat(tx(()->service.run(owner,room,lease)).reasonCode()).isEqualTo("BASKET_EXPIRY_SETTLEMENT_REQUIRED");
        operator.attest(new MindOptionSettlementController.Input(far,new BigDecimal("150"),"FOSett_prce_01122026.csv","d".repeat(64)),auth);
        var result=tx(()->service.run(owner,room,lease));
        assertThat(result.realizedPnlDeltaPaise()).isEqualTo(29955L);
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(INITIAL+29955);
        assertThat(new CustomerPaperSharedWalletAuditService(jdbc).inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
        verifyNoInteractions(live);
    }
    @Test
    void researchWorkspaceActivatesWithoutEnablingAutomationAndPreservesPause(){
        UUID seed=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",seed).query(UUID.class).single();
        var automation=mock(CustomerMindFnoPaperAutomationService.class);
        var provisioner=new MindAutoPaperRoomProvisioner(jdbc,wallets,automation,owner.toString());
        var spec=MindAutoPaperRoomProvisioner.RESEARCH_ROOMS.stream()
            .filter(r->"EQUITY_SWING".equals(r.engine())).findFirst().orElseThrow();
        provisioner.ensure(owner,spec);
        UUID room=jdbc.sql("SELECT id FROM customer_trading_room WHERE user_id=:owner AND mind_engine='EQUITY_SWING'")
            .param("owner",owner).query(UUID.class).single();
        assertThat(wallets.get(owner,room).halted()).isFalse();
        wallets.setPaused(owner,room,true);
        provisioner.ensure(owner,spec);
        assertThat(wallets.get(owner,room).halted()).isTrue();
        assertThat(wallets.ledger(owner,room)).hasSize(1);
        verifyNoInteractions(automation);
    }

    @Test
    void managedOptionCreditsOnlyDeficitAndReconcilesWithoutProfit(){
        UUID room=fundedRoom();
        UUID owner=jdbc.sql("SELECT user_id FROM customer_trading_room WHERE id=:room")
            .param("room",room).query(UUID.class).single();
        jdbc.sql("UPDATE customer_trading_room SET mind_engine='OPTIONS_INTRADAY' WHERE id=:room")
            .param("room",room).update();
        var source=mock(UpstoxAnalyticsSource.class);
        var feed=mock(UpstoxFnoV3LiveFeedService.class);
        when(source.enabled()).thenReturn(true);
        when(source.currentFnoOptionContracts(UNDERLYING,EXPIRY)).thenReturn(List.of(
            new UpstoxAnalyticsSource.FnoOptionContract(UNDERLYING,CONTRACT,EXPIRY,
                new BigDecimal("26000"),"CE",65,new BigDecimal(".05"),"NIFTY TEST LONG CE")));
        quote(feed,"99.00","100.00");
        var orders=new CustomerPaperFnoOrderService(jdbc,source,feed,calendar,Clock.fixed(NOW,ZoneOffset.UTC),true,true);
        var fill=tx(()->orders.submit(owner,room,"managed-unlimited-entry",CONTRACT,EXPIRY,"BUY",20,new BigDecimal("100")));
        assertThat(fill.cashAfterPaise()).isZero();
        assertThat(fill.realizedPnlDeltaPaise()).isZero();
        long credited=jdbc.sql("SELECT COALESCE(SUM(amount_paise),0)::bigint FROM mind_paper_simulation_credit WHERE room_id=:room")
            .param("room",room).query(Long.class).single();
        assertThat(credited).isEqualTo(fill.notionalPaise()+fill.estimatedFeesPaise()-INITIAL);
        assertThat(new CustomerPaperSharedWalletAuditService(jdbc).inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
    }
}
