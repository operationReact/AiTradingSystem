package in.aitradingsystem.paper;

import static org.assertj.core.api.Assertions.assertThat;

import in.aitradingsystem.domain.ProductType;
import in.aitradingsystem.domain.Side;
import in.aitradingsystem.support.AbstractApprovalPaperIT;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Kill switch and square-off against the real PAPER engine, risk policy and database. Builds on the shared
 * approval fixture (isolated catalogue, auto-approved policy, persisted market state) and a dedicated test
 * symbol, so it never touches positions created by other suites.
 */
class KillSwitchSquareOffIT extends AbstractApprovalPaperIT {
    private static final String SYMBOL = "KILLSW-IT";
    private static final BigDecimal PRICE = new BigDecimal("500.00");

    @Autowired PaperTradingService trading;
    @Autowired KillSwitchService killSwitch;
    @Autowired PortfolioSquareOffService squareOff;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void arrange() {
        resetSwitch();
        market(SYMBOL, PRICE);
    }

    @AfterEach void teardown() {
        resetSwitch();
    }

    @Test void haltBlocksNewEntryButAuthorizedExitStillExecutes() {
        var buy = trading.placeOrder(entry(Side.BUY, 10), "ks-buy-" + UUID.randomUUID());
        assertThat(buy.order().status()).isEqualTo("FILLED");

        var activation = killSwitch.activate("IT kill switch activation", "it-operator");
        assertThat(activation.status().halted()).isTrue();
        assertThat(activation.status().reason()).isEqualTo("IT kill switch activation");

        // New exposure is refused while halted.
        var blocked = trading.placeOrder(entry(Side.BUY, 5), "ks-blocked-" + UUID.randomUUID());
        assertThat(blocked.order().status()).isEqualTo("REJECTED");

        // The authorized exit SELL still executes under the halt, and the position closes.
        var result = squareOff.squareOffPosition(SYMBOL, "ks-squareoff-0001", "it-operator");
        assertThat(result.positionsFound()).isEqualTo(1);
        assertThat(result.submitted()).isEqualTo(1);
        assertThat(heldQuantity()).isZero();
    }

    @Test void retryingTheSameSquareOffRequestNeverSellsTwice() {
        trading.placeOrder(entry(Side.BUY, 10), "ks-buy-" + UUID.randomUUID());
        var first = squareOff.squareOffPosition(SYMBOL, "ks-retry-0001", "it-operator");
        var second = squareOff.squareOffPosition(SYMBOL, "ks-retry-0001", "it-operator");
        assertThat(first.submitted()).isEqualTo(1);
        // The second request finds nothing open and sells nothing further.
        assertThat(second.positionsFound()).isZero();
        assertThat(second.submitted()).isZero();
        assertThat(heldQuantity()).isZero();
    }

    @Test void haltPersistsAcrossFreshReadsAndDeactivationRestoresEntries() {
        killSwitch.activate("persistence check", "it-operator");
        Boolean persisted = jdbc.queryForObject(
            "SELECT new_orders_halted FROM trading_control WHERE id = 1", Boolean.class);
        assertThat(persisted).isTrue();
        assertThat(killSwitch.status().halted()).isTrue();

        var cleared = killSwitch.deactivate("persistence check cleared", "it-operator");
        assertThat(cleared.halted()).isFalse();
        var entry = trading.placeOrder(entry(Side.BUY, 1), "ks-restored-" + UUID.randomUUID());
        assertThat(entry.order().status()).isNotEqualTo("REJECTED");
    }

    private void resetSwitch() {
        jdbc.update("UPDATE trading_control SET new_orders_halted = FALSE, reason = 'kill switch it reset', "
            + "updated_at = now() WHERE id = 1");
        jdbc.update("DELETE FROM paper_position WHERE symbol = ?", SYMBOL);
    }

    private int heldQuantity() {
        Integer qty = jdbc.queryForObject(
            "SELECT COALESCE(SUM(quantity),0) FROM paper_position WHERE symbol = ?", Integer.class, SYMBOL);
        return qty == null ? 0 : qty;
    }

    private OrderCommand entry(Side side, int quantity) {
        // The engine resolves the instrument from the symbol in the active catalogue; the ninth component is an
        // optional trailing-stop percent, which is not used here.
        return new OrderCommand(SYMBOL, side, quantity, PRICE, new BigDecimal("490.00"),
            new BigDecimal("530.00"), NOW, ProductType.INTRADAY, null, "MANUAL", "CUSTOMER_ORDER");
    }
}
