package in.aitradingsystem.tradingrooms;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class CustomerPortfolioHistoryControllerTest {
    private CustomerPortfolioReadController.HoldingRow holding(BigDecimal value) {
        return new CustomerPortfolioReadController.HoldingRow(
            "SBIN", null, BigDecimal.ONE, value, value, null, null, null, "BROKER_REPORTED");
    }

    @Test
    void onlyCompleteHoldingsCanBeObserved() {
        assertEquals(new BigDecimal("300.50"),
            CustomerPortfolioHistoryController.completeBrokerValue(List.of(
                holding(new BigDecimal("100.00")), holding(new BigDecimal("200.50")))));
        assertNull(CustomerPortfolioHistoryController.completeBrokerValue(List.of(
            holding(new BigDecimal("100")), holding(null))));
        assertNull(CustomerPortfolioHistoryController.completeBrokerValue(List.of(
            holding(new BigDecimal("-1")))));
        assertEquals(BigDecimal.ZERO,
            CustomerPortfolioHistoryController.completeBrokerValue(List.of()));
    }

    @Test
    void unauthenticatedHistoryAndCaptureAreRejectedBeforeDatabaseAccess() {
        var controller = new CustomerPortfolioHistoryController(null, null, null,
            Optional.empty(), null, null, Clock.systemUTC());
        assertEquals(401, assertThrows(ResponseStatusException.class,
            () -> controller.history("PAPER", null)).getStatusCode().value());
        assertEquals(401, assertThrows(ResponseStatusException.class,
            () -> controller.observe("PAPER", null)).getStatusCode().value());
    }
}
