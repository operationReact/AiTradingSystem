package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.CustomerIdentityStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestPropertySource(properties="MINTTICK_ANGEL_ONE_OWNER_SUB=delivery-api-acceptance-owner")
class CustomerTradingDeliveryProgressIT extends AbstractPostgresIT {
    private static final String PATH="/api/customer/mind/v1/delivery-progress";
    private static final String ISSUER="https://issuer.example/delivery-acceptance";
    private static final String OWNER="delivery-api-acceptance-owner";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired CustomerIdentityStore identities;
    @Autowired TradingDeliveryObservationService observations;

    private RequestPostProcessor customer(String subject) {
        return jwt().jwt(token->token.issuer(ISSUER).subject(subject))
            .authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"));
    }

    @Test void ownerGetsFreshDatabaseSnapshotWithoutCacheOrTradingAuthority() throws Exception {
        identities.provisionVerifiedIdentity("cognito",ISSUER,OWNER,"Owner fixture",
            OWNER+"@example.test");
        assertThat(observations.capture(OWNER)).isTrue();
        var response=mvc.perform(get(PATH).with(customer(OWNER)))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andReturn().getResponse().getContentAsString();
        // Optional test-only export consumed by the platform journey; no production data or JWTs.
        String fixturePath=System.getenv("DELIVERY_ACCEPTANCE_FIXTURE");
        if(fixturePath!=null&&!fixturePath.isBlank())
            java.nio.file.Files.writeString(java.nio.file.Path.of(fixturePath),response);
        var doc=json.readTree(response);
        assertThat(doc.path("tickets").size()).isEqualTo(93);
        assertThat(doc.path("tradingAuthority").asBoolean(true)).isFalse();
        assertThat(doc.path("observations").isArray()).isTrue();
        boolean registryFound=false;
        for(var observation:doc.path("observations")) {
            if("REGISTERED_TICKET_DEFINITIONS".equals(observation.path("metric").asText())) {
                assertThat(observation.path("count").asLong()).isEqualTo(93);
                assertThat(observation.path("state").asText()).isEqualTo("OBSERVED");
                registryFound=true;
            }
        }
        assertThat(registryFound).isTrue();
        mvc.perform(get(PATH).with(customer(OWNER+"-foreign"))).andExpect(status().isForbidden());
        mvc.perform(get(PATH).with(jwt().jwt(token->token.issuer(ISSUER).subject(OWNER))
            .authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))).andExpect(status().isForbidden());
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
    }
}
