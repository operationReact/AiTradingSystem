package in.aitradingsystem.api;

import in.aitradingsystem.tradingrooms.MindOwnerCapitalRiskService;
import in.aitradingsystem.tradingrooms.MindPaperLifecycleEvidenceService;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerMindPaperRuntimeEvidenceControllerTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final MindOwnerCapitalRiskService risk=mock(MindOwnerCapitalRiskService.class);
    private final MindPaperLifecycleEvidenceService lifecycle=mock(MindPaperLifecycleEvidenceService.class);
    private final CustomerIdentityStore identities=mock(CustomerIdentityStore.class);
    private final CustomerMindPaperRuntimeEvidenceController controller=
            new CustomerMindPaperRuntimeEvidenceController(jdbc,risk,lifecycle,identities,Clock.systemUTC(),"owner-subject");
    private JwtAuthenticationToken token(String subject,String role){
        var jwt=Jwt.withTokenValue("test-only").header("alg","none")
                .issuer("https://example.test").subject(subject).build();
        return new JwtAuthenticationToken(jwt,List.of(new SimpleGrantedAuthority(role)));
    }
    @Test void nonOwnerWrongRoleAndUnlinkedIdentityCannotReadPrivateEvidence(){
        assertThrows(ResponseStatusException.class,()->controller.evidence(null,null));
        assertThrows(ResponseStatusException.class,()->controller.evidence(token("other","ROLE_CUSTOMER"),null));
        assertThrows(ResponseStatusException.class,()->controller.evidence(token("owner-subject","ROLE_ADMIN"),null));
        when(identities.find("cognito","https://example.test","owner-subject")).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class,()->controller.evidence(token("owner-subject","ROLE_CUSTOMER"),null));
        verifyNoInteractions(jdbc,risk,lifecycle);
    }
}
