package in.aitradingsystem.paper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.domain.Side;
import in.aitradingsystem.support.AbstractApprovalPaperIT;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Real API, risk, approval and settlement with the production server-quote requirement switched on. */
@TestPropertySource(properties = "app.paper.equity.server-quote.required=true")
class ServerQuotePaperOrderApiIT extends AbstractApprovalPaperIT {
    private static final String SYMBOL = "P7QUOTE";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;

    @AfterEach
    void removeTicks() {
        jdbc.sql("DELETE FROM market_last_tick WHERE instrument_id IN (SELECT instrument_id FROM instrument_master WHERE trading_symbol = :s)")
            .param("s", SYMBOL).update();
    }

    @Test
    void entryAndExitFillAtTheServerQuoteWithSlippageNotTheCallerPrice() throws Exception {
        market(SYMBOL, new BigDecimal("100"));
        tick(new BigDecimal("101.0000"), NOW.minusSeconds(5));
        BigDecimal slippage = jdbc.sql("SELECT slippage_rate FROM risk_policy_config WHERE active").query(BigDecimal.class).single();

        UUID buy = submit("BUY", "100.00", true);
        assertThat(orderStatus(buy)).isEqualTo("FILLED");
        assertThat(fillPrice(buy)).isEqualByComparingTo(PaperExecutionModel.fillPrice(Side.BUY, new BigDecimal("101.0000"), slippage));
        assertThat(fillPrice(buy)).isGreaterThan(new BigDecimal("101.0000"));
        assertThat(audit(buy, "marketPrice")).isEqualTo("101.0000");
        assertThat(audit(buy, "marketPriceSource")).isEqualTo("MARKET_LAST_TICK");
        assertThat(audit(buy, "marketPriceAsOf")).isEqualTo(NOW.minusSeconds(5).toString());

        tick(new BigDecimal("103.0000"), NOW.minusSeconds(2));
        UUID sell = submit("SELL", "100.00", false);
        assertThat(orderStatus(sell)).isEqualTo("FILLED");
        assertThat(fillPrice(sell)).isEqualByComparingTo(PaperExecutionModel.fillPrice(Side.SELL, new BigDecimal("103.0000"), slippage));
        assertThat(fillPrice(sell)).isLessThan(new BigDecimal("103.0000"));
        assertThat(audit(sell, "marketPrice")).isEqualTo("103.0000");
    }

    @Test
    void staleServerQuoteFailsTheOrderWithoutAFill() throws Exception {
        market(SYMBOL, new BigDecimal("100"));
        tick(new BigDecimal("100.0000"), NOW.minusSeconds(60));
        UUID order = submit("BUY", "100.00", true);
        assertNoFill(order, "PAPER_QUOTE_STALE");
    }

    @Test
    void missingServerQuoteFailsTheOrderEvenWithACandleMark() throws Exception {
        market(SYMBOL, new BigDecimal("100"));
        UUID order = submit("BUY", "100.00", true);
        assertNoFill(order, "PAPER_QUOTE_MISSING");
    }

    @Test
    void callerPriceFarFromTheServerQuoteIsRejectedNotFilled() throws Exception {
        market(SYMBOL, new BigDecimal("100"));
        tick(new BigDecimal("150.0000"), NOW.minusSeconds(3));
        UUID order = submit("BUY", "100.00", true);
        assertNoFill(order, "PAPER_QUOTE_REFERENCE_MISMATCH");
    }

    private void tick(BigDecimal ltp, Instant at) {
        jdbc.sql("""
            INSERT INTO market_last_tick (instrument_id, session_date, ltp, exchange_at, updated_at)
            SELECT i.instrument_id, :day, :ltp, :at, now()
              FROM instrument_master i
              JOIN instrument_catalogue_state s ON s.singleton_id = 1 AND s.active_version = i.catalogue_version
             WHERE i.trading_symbol = :s
            ON CONFLICT (instrument_id) DO UPDATE SET ltp = EXCLUDED.ltp, exchange_at = EXCLUDED.exchange_at,
                session_date = EXCLUDED.session_date, updated_at = now()
            """).param("day", LocalDate.ofInstant(at, java.time.ZoneId.of("Asia/Kolkata")))
            .param("ltp", ltp).param("at", at.atOffset(ZoneOffset.UTC)).param("s", SYMBOL).update();
    }

    private UUID submit(String side, String reference, boolean withLevels) throws Exception {
        String levels = withLevels ? "\"stopLoss\":95.00,\"target\":110.00," : "";
        String body = """
            {"symbol":"%s","side":"%s","quantity":1,"referencePrice":%s,%s
             "signalGeneratedAt":"%s","productType":"DELIVERY","orderType":"MARKET"}
            """.formatted(SYMBOL, side, reference, levels, NOW);
        String created = mvc.perform(post("/api/paper-orders")
                .header("X-API-Key", API_KEY).header("Idempotency-Key", "p7-quote-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(created).path("order").path("id").asText());
    }

    private String orderStatus(UUID order) {
        return jdbc.sql("SELECT status FROM paper_order WHERE id = :id").param("id", order).query(String.class).single();
    }

    private BigDecimal fillPrice(UUID order) {
        return jdbc.sql("SELECT fill_price FROM paper_fill WHERE order_id = :id").param("id", order)
            .query(BigDecimal.class).single();
    }

    private String audit(UUID order, String field) {
        return jdbc.sql("SELECT details ->> :f FROM audit_event WHERE event_type = 'ORDER_FILLED' AND entity_id = :id")
            .param("f", field).param("id", order.toString()).query(String.class).single();
    }

    private void assertNoFill(UUID order, String reason) {
        assertThat(orderStatus(order)).isEqualTo("FAILED");
        assertThat(jdbc.sql("SELECT rejection_reason FROM paper_order WHERE id = :id").param("id", order)
            .query(String.class).single()).isEqualTo(reason);
        assertThat(jdbc.sql("SELECT count(*) FROM paper_fill WHERE order_id = :id").param("id", order)
            .query(Integer.class).single()).isZero();
    }
}
