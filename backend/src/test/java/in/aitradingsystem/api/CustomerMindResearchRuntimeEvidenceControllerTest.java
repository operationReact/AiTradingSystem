package in.aitradingsystem.api;

import in.aitradingsystem.mind.MindAdaptiveOutcomeService;
import in.aitradingsystem.provider.trendlyne.TrendlyneMindResearchService;
import in.aitradingsystem.provider.trendlyne.TrendlyneVerifiedEnrichmentWorker;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerMindResearchRuntimeEvidenceControllerTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final CustomerIdentityStore identities=mock(CustomerIdentityStore.class);
    private final CustomerMindResearchRuntimeEvidenceController controller=
        new CustomerMindResearchRuntimeEvidenceController(jdbc,identities,
          mock(TrendlyneMindResearchService.class),mock(TrendlyneVerifiedEnrichmentWorker.class),
          Clock.systemUTC(),mock(MindAdaptiveOutcomeService.class),"owner-subject");
    private JwtAuthenticationToken token(String subject,String role){
        var jwt=Jwt.withTokenValue("test-only").header("alg","none")
            .issuer("https://example.test").subject(subject).build();
        return new JwtAuthenticationToken(jwt,List.of(new SimpleGrantedAuthority(role)));
    }
    @Test void forwardReceiptsRejectNonOwnerAndUnlinkedCustomer(){
        assertThrows(ResponseStatusException.class,()->controller.forwardReceipts(null,100));
        assertThrows(ResponseStatusException.class,()->controller.forwardReceipts(token("other","ROLE_CUSTOMER"),100));
        assertThrows(ResponseStatusException.class,()->controller.forwardReceipts(token("owner-subject","ROLE_ADMIN"),100));
        when(identities.find("cognito","https://example.test","owner-subject")).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class,()->controller.forwardReceipts(token("owner-subject","ROLE_CUSTOMER"),100));
        verifyNoInteractions(jdbc);
    }
    @Test void ownerQueryLimitIsBoundedBeforeDatabaseAccess(){
        when(identities.find("cognito","https://example.test","owner-subject")).thenReturn(Optional.of(
          new CustomerIdentityStore.CustomerAccount(UUID.randomUUID(),"ACTIVE","CUSTOMER","Owner","owner@example.test")));
        var auth=token("owner-subject","ROLE_CUSTOMER");
        assertEquals(400,assertThrows(ResponseStatusException.class,()->controller.forwardReceipts(auth,0)).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->controller.forwardReceipts(auth,201)).getStatusCode().value());
        verifyNoInteractions(jdbc);
    }
}
