package in.aitradingsystem.tradingrooms;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class OwnerLiveEquityBrokerEvidenceTest {
    private static final ObjectMapper JSON=new ObjectMapper();

    @Test void emptyBookDoesNotProveSchema() throws Exception {
        var result=OwnerLiveEquityBrokerEvidence.inspect(JSON.readTree("[]"),Set.of("quantity"),false,false);
        assertThat(result.status()).isEqualTo("EMPTY_NO_SCHEMA_EVIDENCE");
        assertThat(result.count()).isZero();
        assertThat(result.observedRequiredKeys()).isEmpty();
    }

    @Test void onlyAllowlistedKeysAndCountsLeaveTheProbe() throws Exception {
        var result=OwnerLiveEquityBrokerEvidence.inspect(
            JSON.readTree("[{\"quantity\":10,\"orderstatus\":\"complete\",\"token\":\"SECRET\"}]"),
            Set.of("quantity"),false,true);
        assertThat(result.status()).isEqualTo("REQUIRED_KEYS_PRESENT");
        assertThat(result.observedRequiredKeys()).containsExactly("orderstatus","quantity");
        assertThat(JSON.writeValueAsString(result)).doesNotContain("SECRET","token","complete");
    }

    @Test void malformedRowsAreNotTreatedAsPositionEvidence() throws Exception {
        var keys=Set.of("exchange","symboltoken","producttype","netqty","realised");
        var result=OwnerLiveEquityBrokerEvidence.inspect(
            JSON.readTree("[{\"exchange\":\"INVALID\",\"symboltoken\":\"2885\",\"producttype\":\"INTRADAY\",\"netqty\":1,\"realised\":0}]"),
            keys,true,false);
        assertThat(result.status()).isEqualTo("POSITION_PARSER_REJECTED");
        assertThat(OwnerLiveEquityBrokerEvidence.inspect(JSON.readTree("{}"),keys,true,false).status())
            .isEqualTo("INVALID_RESPONSE");
    }

    @Test void missingStatusIsNotCompleteOrderEvidence() throws Exception {
        var result=OwnerLiveEquityBrokerEvidence.inspect(JSON.readTree("[{\"quantity\":1}]"),
            Set.of("quantity"),false,true);
        assertThat(result.status()).isEqualTo("REQUIRED_KEYS_MISSING");
    }
}
