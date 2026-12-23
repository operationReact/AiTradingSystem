package in.aitradingsystem.mind;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class RupeesTest {
    @Test void groupsTheIndianWay() {
        assertEquals("₹0", Rupees.of(0));
        assertEquals("₹999", Rupees.of(99_900));
        assertEquals("-₹24,108", Rupees.of(-2_410_800));
        assertEquals("₹2,00,000", Rupees.of(20_000_000));
        assertEquals("₹1,23,45,678", Rupees.of(1_234_567_800));
    }
}
