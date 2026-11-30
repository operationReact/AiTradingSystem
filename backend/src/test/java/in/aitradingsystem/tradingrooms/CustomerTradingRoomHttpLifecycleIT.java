package in.aitradingsystem.tradingrooms;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class CustomerTradingRoomHttpLifecycleIT extends AbstractPostgresIT {
    private static final String PATH = "/api/customer/trading-rooms";
    private static final String ISSUER = "https://issuer.example/room-http-lifecycle";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired CustomerIdentityStore identities;

    @Test
    void ownerCanDeleteAnEmptyDraftWhileOtherSessionsAndFundedRoomsAreProtected() throws Exception {
        var owner = customer();
        var foreign = customer();
        String draft = create(owner, "LIVE", "FNO", "DRAFT");
        String funded = create(owner, "PAPER", "EQUITY", "PAPER_FUNDED");

        mvc.perform(get(PATH).with(foreign))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(draft).with(foreign)).andExpect(status().isNotFound());
        mvc.perform(delete(draft)).andExpect(status().isUnauthorized());
        mvc.perform(delete(draft).with(foreign)).andExpect(status().isNotFound());

        mvc.perform(put(draft + "/name").with(owner).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("name", "Renamed draft"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Renamed draft"))
            .andExpect(jsonPath("$.marketScope").value("FNO")).andExpect(jsonPath("$.mode").value("LIVE"));
        mvc.perform(delete(funded).with(owner)).andExpect(status().isConflict());
        mvc.perform(delete(draft).with(owner)).andExpect(status().isNoContent());
        mvc.perform(get(draft).with(owner)).andExpect(status().isNotFound());
        mvc.perform(get(funded).with(owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PAPER_FUNDED"))
            .andExpect(jsonPath("$.marketScope").value("EQUITY"));
    }

    private String create(RequestPostProcessor owner, String mode, String scope, String roomStatus)
            throws Exception {
        var payload = Map.of("name", "Fixture " + mode, "focus", "SWING", "plannedBudgetInr", 20000,
            "riskPreference", "BALANCED", "mode", mode, "marketScope", scope);
        var result = mvc.perform(post(PATH).with(owner).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload)))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value(roomStatus))
            .andReturn();
        return PATH + "/" + json.readTree(result.getResponse().getContentAsString()).path("id").asText();
    }

    private RequestPostProcessor customer() {
        String subject = "room-http-" + UUID.randomUUID();
        identities.provisionVerifiedIdentity("cognito", ISSUER, subject, "Room fixture", subject + "@example.test");
        return jwt().jwt(token -> token.issuer(ISSUER).subject(subject))
            .authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"));
    }
}
