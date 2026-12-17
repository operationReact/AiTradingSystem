package in.aitradingsystem.api;

import in.aitradingsystem.provider.trendlyne.TrendlynePersonalQuotaGateway;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OwnerTrendlyneStatusControllerTest {
    private JwtAuthenticationToken identity(String subject, String role) {
        var jwt = Jwt.withTokenValue("synthetic").header("alg","RS256")
            .subject(subject).issuedAt(Instant.EPOCH).expiresAt(Instant.EPOCH.plusSeconds(3600)).build();
        return new JwtAuthenticationToken(jwt,List.of(new SimpleGrantedAuthority(role)));
    }

    @Test void fixedDiagnosticRequiresExactOwnerAndNeverAcceptsOtherRoles() {
        var gateway = mock(TrendlynePersonalQuotaGateway.class);
        var controller = new OwnerTrendlyneStatusController("owner",gateway,null);
        for (var caller : List.of(identity("other","ROLE_CUSTOMER"),
                identity("owner","ROLE_OPERATOR"),identity("owner","ROLE_ADMIN"))) {
            assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> controller.verify(caller)).getStatusCode().value());
        }
        assertEquals(403,assertThrows(ResponseStatusException.class,
            () -> controller.verify(null)).getStatusCode().value());
        assertEquals(403,assertThrows(ResponseStatusException.class,
            () -> new OwnerTrendlyneStatusController("",gateway,null).verify(identity("owner","ROLE_CUSTOMER"))).getStatusCode().value());
        verifyNoInteractions(gateway);
        var result = controller.verify(identity("owner","ROLE_CUSTOMER"));
        assertEquals(200,result.getStatusCode().value());
        assertEquals("no-store",result.getHeaders().getCacheControl());
        verify(gateway).verifyConnectivity();
    }

    @Test void exactOwnerCustomerOnly() {
        var gateway = mock(TrendlynePersonalQuotaGateway.class);
        var controller = new OwnerTrendlyneStatusController("owner",gateway,null);
        assertEquals(403,assertThrows(ResponseStatusException.class,
            () -> controller.status(identity("other","ROLE_CUSTOMER"))).getStatusCode().value());
        assertEquals(403,assertThrows(ResponseStatusException.class,
            () -> controller.status(identity("owner","ROLE_ADMIN"))).getStatusCode().value());
        assertEquals(403,assertThrows(ResponseStatusException.class,
            () -> controller.status(null)).getStatusCode().value());
        assertEquals(403,assertThrows(ResponseStatusException.class,
            () -> new OwnerTrendlyneStatusController("",gateway,null).status(identity("owner","ROLE_CUSTOMER"))).getStatusCode().value());
        verifyNoInteractions(gateway);
        var result = controller.status(identity("owner","ROLE_CUSTOMER"));
        assertEquals(200,result.getStatusCode().value());
        assertEquals("no-store",result.getHeaders().getCacheControl());
        verify(gateway).status();
    }

    @Test void authenticatedOwnerUsesExplicitResearchWithoutDiagnostic() {
        var gateway = mock(TrendlynePersonalQuotaGateway.class);
        var research = mock(in.aitradingsystem.provider.trendlyne.TrendlyneCategoryResearchService.class);
        var controller = new OwnerTrendlyneStatusController("owner",gateway,research);
        var category = in.aitradingsystem.provider.trendlyne.TrendlyneCategoryResearchService.Category.NEWS;
        var request = new OwnerTrendlyneStatusController.ResearchRequest(category,"INFY");
        assertEquals(403,assertThrows(ResponseStatusException.class,
            () -> controller.research(identity("other","ROLE_CUSTOMER"),request)).getStatusCode().value());
        verifyNoInteractions(research,gateway);
        var result = controller.research(identity("owner","ROLE_CUSTOMER"),request);
        assertEquals(200,result.getStatusCode().value());
        assertEquals("no-store",result.getHeaders().getCacheControl());
        verify(research).researchForOwner(category,"INFY");
        verifyNoInteractions(gateway);
    }

    @org.junit.jupiter.api.Test
    void researchRejectsNonOwnerAndUnlistedCategory() {
        var controller = new OwnerTrendlyneStatusController("owner",null,null);
        var ok = new OwnerTrendlyneStatusController.ResearchRequest(
            in.aitradingsystem.provider.trendlyne.TrendlyneCategoryResearchService.Category.OVERVIEW,"INFY");
        org.junit.jupiter.api.Assertions.assertEquals(403, org.junit.jupiter.api.Assertions.assertThrows(
            org.springframework.web.server.ResponseStatusException.class,
            () -> controller.research(identity("other","ROLE_CUSTOMER"),ok)).getStatusCode().value());
        var portfolio = new OwnerTrendlyneStatusController.ResearchRequest(
            in.aitradingsystem.provider.trendlyne.TrendlyneCategoryResearchService.Category.PORTFOLIO,"INFY");
        org.junit.jupiter.api.Assertions.assertEquals(400, org.junit.jupiter.api.Assertions.assertThrows(
            org.springframework.web.server.ResponseStatusException.class,
            () -> controller.research(identity("owner","ROLE_CUSTOMER"),portfolio)).getStatusCode().value());
    }
}
