package in.aitradingsystem.tradingrooms;
import java.math.BigDecimal;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionSettlementControllerTest {
    @Test void onlyExpiryDayAfterCloseAndMatchingReportAreAccepted(){
        var date=LocalDate.of(2026,12,22);
        var input=new MindOptionSettlementController.Input(date,new BigDecimal("24500.25"),
            "FOSett_prce_22122026.csv","a".repeat(64));
        assertFalse(MindOptionSettlementController.valid(input,Instant.parse("2026-12-22T10:09:59Z")));
        assertTrue(MindOptionSettlementController.valid(input,Instant.parse("2026-12-22T10:10:00Z")));
        assertFalse(MindOptionSettlementController.valid(new MindOptionSettlementController.Input(date,
            input.underlyingPrice(),"FOSett_prce_21122026.csv",input.sourceSha256()),Instant.parse("2026-12-23T10:10:00Z")));
        assertFalse(MindOptionSettlementController.valid(new MindOptionSettlementController.Input(date,
            BigDecimal.ZERO,input.sourceFile(),input.sourceSha256()),Instant.parse("2026-12-23T10:10:00Z")));
    }
}
