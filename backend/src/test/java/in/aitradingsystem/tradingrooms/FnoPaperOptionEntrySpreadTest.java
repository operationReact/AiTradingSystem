package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FnoPaperOptionEntrySpreadTest {
    @Test void boundaryAndInvalidQuotes() {
        assertTrue(FnoPaperOptionEntrySpread.acceptable(new BigDecimal("95"),new BigDecimal("100")));
        assertFalse(FnoPaperOptionEntrySpread.acceptable(new BigDecimal("94.99"),new BigDecimal("100")));
        assertFalse(FnoPaperOptionEntrySpread.acceptable(new BigDecimal("101"),new BigDecimal("100")));
        assertFalse(FnoPaperOptionEntrySpread.acceptable(null,new BigDecimal("100")));
        assertFalse(FnoPaperOptionEntrySpread.acceptable(BigDecimal.ZERO,new BigDecimal("100")));
    }
}
