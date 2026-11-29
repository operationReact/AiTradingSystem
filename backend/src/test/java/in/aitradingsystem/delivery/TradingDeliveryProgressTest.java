package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class TradingDeliveryProgressTest {
    @Test void rejectUnreviewedVerificationAndUnsafeReferences() {
        var key=UUID.randomUUID();
        var revision="a".repeat(40);
        assertThatThrownBy(()->TradingDeliveryProgressService.validate(
            new TradingDeliveryProgressService.Request(key,0,1,"VERIFIED","CI",
                "https://github.com/operationReact/AiTradingSystem/pull/2148",revision,"TEST")))
            .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->TradingDeliveryProgressService.validate(
            new TradingDeliveryProgressService.Request(key,0,1,"REVIEW","CI",
                "https://unapproved.example/path",revision,"TEST")))
            .isInstanceOf(ResponseStatusException.class);
    }
}
