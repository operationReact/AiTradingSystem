package in.aitradingsystem.provider.upstox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class OwnerPrivateDailyHistoryControllerTest {
    private final OwnerPrivateDailyHistoryService service = mock(OwnerPrivateDailyHistoryService.class);
    private final OwnerPrivateDailyHistoryController controller =
            new OwnerPrivateDailyHistoryController(service);
    private final LocalDate day = LocalDate.of(2026, 12, 1);

    private JwtAuthenticationToken customer(String subject) {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "none")
                .subject(subject)
                .issuedAt(Instant.parse("2026-12-02T00:00:00Z"))
                .expiresAt(Instant.parse("2026-12-03T00:00:00Z"))
                .build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
    }

    @Test
    void ownerCustomerCanRequestBoundedAcquisition() {
        var authentication = customer("owner-subject-1");
        var request = new OwnerPrivateDailyHistoryController.Request(17, day, day);
        var expected = new OwnerPrivateDailyHistoryService.Result(17, "RELIANCE-EQ",
                "UPSTOX_OWNER_PRIVATE", day, day, 1, 1, 1, true, "SUCCEEDED");
        when(service.authorizes("owner-subject-1")).thenReturn(true);
        when(service.acquire("owner-subject-1", 17, day, day)).thenReturn(expected);

        var response = controller.acquire(authentication, request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo(expected);
        verify(service).acquire("owner-subject-1", 17, day, day);
    }

    @Test
    void nonOwnerCustomerCannotAcquireOwnerData() {
        when(service.authorizes("different-subject")).thenReturn(false);

        var response = controller.acquire(customer("different-subject"),
                new OwnerPrivateDailyHistoryController.Request(17, day, day));

        assertThat(response.getStatusCode().value()).isEqualTo(403);
        verify(service).authorizes("different-subject");
    }
}
