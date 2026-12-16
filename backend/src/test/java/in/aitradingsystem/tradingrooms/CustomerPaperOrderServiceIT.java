package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.UserAccountStore;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;

/** Real Postgres proof of owner isolation, position/cash conservation and retry
 *  idempotency. Uses a frozen market-session clock; never calls a broker. */
class CustomerPaperOrderServiceIT extends AbstractPostgresIT {
    private static final Instant NOW = Instant.parse("2026-11-12T04:00:00Z");

    @Autowired JdbcClient jdbc;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @Autowired UserAccountStore users;
    @Autowired InstrumentMasterService instruments;
    @Autowired MarketLastTickStore lastTicks;
    @Autowired MarketSessionCalendar marketCalendar;
    @Autowired CustomerPaperWalletService wallets;

    /**
     * Each test imports its own 3-row catalogue and expects it to become the
     * active one. The shared integration database may still hold a larger
     * active catalogue from an earlier class (e.g. OfficialCashEquityUniverseIT
     * leaves 4 rows), which the production retention guard correctly rejects as
     * INCOMPLETE_CATALOGUE. Detach the active catalogue so this test starts from
     * the state it assumes. Rows are not deleted: legacy paper tables reference
     * instrument_master and may belong to other test classes.
     */
    @BeforeEach
    void detachActiveCatalogue() {
        jdbc.sql("""
                UPDATE instrument_catalogue_state
                   SET active_version = NULL, activated_at = NULL
                 WHERE singleton_id = 1
                """).update();
    }

    @Test
    void paperBuyRetrySellAndTenantIsolationNeverTouchLive() {
        long instrument = instrument();
        UUID owner = customer();
        UUID stranger = customer();
        UUID room = room(owner,"PAPER");
        wallets.activate(owner,room);
        wallets.setPaused(owner,room,false);
        recordTick(instrument, "100.00", NOW.minusSeconds(2));
        var engine = engine();

        var bought = engine.submit(owner,room,"request_buy_0001",instrument,
            "BUY",1,new BigDecimal("100.05"));
        assertThat(bought.fillPrice()).isEqualByComparingTo("100.00");
        assertThat(bought.notionalPaise()).isEqualTo(10_000L);
        assertThat(bought.feesPaise()).isEqualTo(100L);
        assertThat(engine.orders(owner,room)).hasSize(1);
        assertThat(engine.positions(owner,room)).hasSize(1);
        assertThat(engine.positions(owner,room).getFirst().quantity()).isEqualTo(1);
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(1_989_900L);
        var repeated = engine.submit(owner,room,"request_buy_0001",instrument,
            "BUY",1,new BigDecimal("100.05"));
        assertThat(repeated.id()).isEqualTo(bought.id());
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(1_989_900L);
        assertThatThrownBy(() -> engine.submit(owner,room,"request_buy_0001",instrument,
            "BUY",2,new BigDecimal("100.05")))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException)ex).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT));

        recordTick(instrument,"101.00",NOW.minusSeconds(1));
        var sold = engine.submit(owner,room,"request_sell_001",instrument,
            "SELL",1,new BigDecimal("100.00"));
        assertThat(sold.notionalPaise()).isEqualTo(10_100L);
        assertThat(sold.realizedPnlDeltaPaise()).isEqualTo(-100L);
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(1_999_900L);
        assertThat(engine.positions(owner,room)).isEmpty();
        assertThat(engine.orders(owner,room)).hasSize(2);

        assertThatThrownBy(() -> engine.orders(stranger,room))
            .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> engine.submit(stranger,room,"wrong_owner_01",
            instrument,"BUY",1,new BigDecimal("110")))
            .isInstanceOf(ResponseStatusException.class);

        UUID live = room(owner,"LIVE");
        assertThatThrownBy(() -> engine.submit(owner,live,"live_not_paper",
            instrument,"BUY",1,new BigDecimal("110")))
            .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void fnoOnlyPaperRoomCannotRouteCashEquityBuy() {
        long instrument = instrument();
        UUID owner = customer();
        UUID room = room(owner, "PAPER");
        jdbc.sql("UPDATE customer_trading_room SET market_scope='FNO' WHERE id=:id")
            .param("id", room).update();
        wallets.activate(owner, room);
        wallets.setPaused(owner, room, false);
        recordTick(instrument, "100.00", NOW.minusSeconds(2));

        assertThatThrownBy(() -> engine().submit(owner, room, "fno_cash_block_01",
                instrument, "BUY", 1, new BigDecimal("100.00")))
            .isInstanceOf(ResponseStatusException.class);
        assertThat(engine().orders(owner, room)).isEmpty();
        assertThat(wallets.get(owner, room).availableCashPaise()).isEqualTo(2_000_000L);
    }

    @Test
    void staleQuoteAndPausedWalletCannotGenerateFills() {
        long instrument = instrument();
        UUID owner = customer();
        UUID room = room(owner,"PAPER");
        wallets.activate(owner,room);
        recordTick(instrument,"100.00",NOW.minusSeconds(2));
        var engine = engine();
        assertThatThrownBy(() -> engine.submit(owner,room,"paused_order_1",
            instrument,"BUY",1,new BigDecimal("100.00")))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("paused");
        wallets.setPaused(owner,room,false);
        recordTick(instrument,"100.00",NOW.minusSeconds(40));
        assertThatThrownBy(() -> engine.submit(owner,room,"stale_order_1",
            instrument,"BUY",1,new BigDecimal("100.00")))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("Fresh verified broker quote");
        assertThat(engine.orders(owner,room)).isEmpty();
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(2_000_000L);
    }

    @Test
    void refreshWithOpenPaperPositionIsRejectedAndExistingPositionCanStillBeSold() {
        long instrument = instrument();
        UUID owner = customer();
        UUID room = room(owner,"PAPER");
        wallets.activate(owner,room);
        wallets.setPaused(owner,room,false);
        recordTick(instrument,"100.00",NOW.minusSeconds(2));
        var engine = engine();
        var bought = engine.submit(owner,room,"catalogue_guard_buy",instrument,
            "BUY",1,new BigDecimal("100.00"));
        var oldVersion = instruments.requireActiveInstrument(instrument).catalogueVersion();
        long cash = wallets.get(owner,room).availableCashPaise();

        var rejected = instruments.importSource(catalogueBytes());
        assertThat(rejected.status()).isEqualTo("FAILED");
        assertThat(rejected.errorCode()).isEqualTo("OPEN_PAPER_POSITION_CATALOGUE_TRANSITION");
        assertThat(instruments.requireActiveInstrument(instrument).catalogueVersion()).isEqualTo(oldVersion);
        assertThat(engine.positions(owner,room).getFirst().instrumentId()).isEqualTo(instrument);
        assertThat(engine.positions(owner,room).getFirst().quantity()).isEqualTo(1);
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(cash);
        assertThat(engine.orders(owner,room).getFirst().id()).isEqualTo(bought.id());

        recordTick(instrument,"101.00",NOW.minusSeconds(1));
        engine.submit(owner,room,"catalogue_guard_sell",instrument,"SELL",1,new BigDecimal("101.00"));
        assertThat(engine.positions(owner,room)).isEmpty();
        assertThat(instruments.importSource(catalogueBytes()).status()).isEqualTo("SUCCEEDED");
        assertThat(engine.orders(owner,room)).hasSize(2);
        assertThat(engine.orders(owner,room)).allMatch(r -> r.instrumentId()==instrument);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void reservedBuyConsumesOnlyOwnHoldAndReturnsExactReceipt() {
        long instrument=instrument();
        UUID owner=customer(),room=room(owner,"PAPER"),key=UUID.randomUUID();
        jdbc.sql("UPDATE customer_trading_room SET market_scope='EQUITY' WHERE id=:id").param("id",room).update();
        jdbc.sql("UPDATE trading_control SET new_orders_halted=FALSE WHERE id=1").update();
        wallets.activate(owner,room);wallets.setPaused(owner,room,false);
        recordTick(instrument,"100.00",NOW.minusSeconds(1));
        var reservations=new MindPaperCashReservationService(
                jdbcTemplate,Clock.fixed(NOW,ZoneOffset.UTC));
        long version=wallets.get(owner,room).ledgerVersion();
        reservations.reserve(owner,room,key,instrument,12000,version,NOW.plusSeconds(60));
        var engine=engine();
        assertThatThrownBy(()->engine.submitReservedBuy(owner,room,key,instrument,2,new BigDecimal("100.00")))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(wallets.get(owner,room).reservedCashPaise()).isEqualTo(12000);
        assertThatThrownBy(()->engine.submit(owner,room,"mm06-hold-"+key,instrument,"BUY",1,new BigDecimal("100.00")))
                .isInstanceOf(ResponseStatusException.class);
        var fill=engine.submitReservedBuy(owner,room,key,instrument,1,new BigDecimal("100.00"));
        assertThat(fill.id()).isEqualTo(engine.submitReservedBuy(owner,room,key,instrument,1,new BigDecimal("100.00")).id());
        assertThat(wallets.get(owner,room).reservedCashPaise()).isZero();
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(1989900);
        assertThat(engine.orders(owner,room)).hasSize(1);
        assertThat(reservations.release(owner,room,key).releaseReason()).isEqualTo("CONSUMED");
        assertThat(wallets.get(owner,room).availableCashPaise()).isEqualTo(1989900);
        assertThat(new CustomerPaperSharedWalletAuditService(jdbc).inspect(owner,room).cashAndRealizedPnlReconciled()).isTrue();
    }

    private CustomerPaperOrderService engine() {
        return new CustomerPaperOrderService(jdbc,instruments,lastTicks,
            marketCalendar,Clock.fixed(NOW,ZoneOffset.UTC));
    }

    private UUID customer() {
        String subject = UUID.randomUUID().toString();
        var user = users.createUser("paper-order-" + subject, "Paper order",
            "paper-order-"+subject+"@example.test","test:customer");
        jdbc.sql("UPDATE app_user SET role='CUSTOMER' WHERE id=:id")
            .param("id",user.id()).update();
        return user.id();
    }

    private UUID room(UUID owner,String mode) {
        UUID room = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO customer_trading_room
                    (id,user_id,name,focus,planned_budget_inr,risk_preference,mode,status)
                VALUES (:id,:user,:name,'INTRADAY',20000,'BALANCED',:mode,'DRAFT')
                """).param("id",room).param("user",owner)
            .param("name","Paper-order-"+room)
            .param("mode",mode).update();
        return room;
    }

    private byte[] catalogueBytes() {
        String data = """
                [
                  {"token":"2885","symbol":"RELIANCE-EQ","name":"RELIANCE",
                   "expiry":"","strike":"-1","lotsize":"1","instrumenttype":"EQ",
                   "exch_seg":"nse_cm","tick_size":"5"},
                  {"token":"3045","symbol":"SBIN-EQ","name":"SBIN",
                   "expiry":"","strike":"-1","lotsize":"1","instrumenttype":"EQ",
                   "exch_seg":"nse_cm","tick_size":"5"},
                  {"token":"11128","symbol":"SBIN-AF","name":"SBIN",
                   "expiry":"","strike":"-1","lotsize":"1","instrumenttype":"EQ",
                   "exch_seg":"nse_cm","tick_size":"5"}
                ]
                """;
        return data.getBytes(StandardCharsets.UTF_8);
    }

    private long instrument() {
        var imported = instruments.importSource(catalogueBytes());
        assertThat(imported.status()).isEqualTo("SUCCEEDED");
        return instruments.activeInstrumentBySymbol("NSE","RELIANCE-EQ")
            .orElseThrow().id();
    }

    private void recordTick(long instrument,String price,Instant when) {
        jdbc.sql("""
                INSERT INTO market_last_tick
                  (instrument_id,session_date,ltp,exchange_at,updated_at)
                VALUES (:id,DATE '2026-11-12',:ltp,:time,NOW())
                ON CONFLICT (instrument_id) DO UPDATE SET
                    ltp=EXCLUDED.ltp,exchange_at=EXCLUDED.exchange_at,updated_at=NOW()
                """).param("id",instrument)
            .param("ltp",new BigDecimal(price)).param("time",java.sql.Timestamp.from(when)).update();
    }
}
