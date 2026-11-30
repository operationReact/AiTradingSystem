package in.aitradingsystem.margin;

import in.aitradingsystem.user.CustomerIdentityStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Customer-scoped, advisory affordability for one intraday order. Reads only; never places or modifies an order.
 */
@RestController
@RequestMapping("/api/customer/order-affordability")
public class OrderAffordabilityController {
    private final OrderAffordabilityService service;
    private final CustomerIdentityStore identities;

    public OrderAffordabilityController(OrderAffordabilityService service, CustomerIdentityStore identities) {
        this.service = service;
        this.identities = identities;
    }

    public record AffordabilityRequest(
            @NotNull OrderAffordabilityService.Broker broker,
            @NotBlank @Size(max = 60) String instrumentKey,
            @Min(1) int quantity,
            @Min(1) int lotSize,
            @NotBlank @Size(max = 4) String product,
            @NotBlank @Size(max = 4) String transactionType,
            @NotNull @DecimalMin("0.01") BigDecimal price,
            @DecimalMin("0.01") BigDecimal stopPrice,
            @DecimalMin("0.01") BigDecimal riskBudget) {}

    @PostMapping
    public ResponseEntity<OrderAffordabilityService.Result> assess(Authentication authentication,
            @Valid @RequestBody AffordabilityRequest request) {
        UUID customer = customer(authentication);
        var result = service.assess(customer, new OrderAffordabilityService.Request(
            request.broker(), request.instrumentKey(), request.quantity(), request.lotSize(),
            request.product(), request.transactionType(), request.price(), request.stopPrice(),
            request.riskBudget()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setProperty("code", "ORDER_AFFORDABILITY_REQUEST_INVALID");
        return problem;
    }

    private UUID customer(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token)
                || token.getAuthorities().stream()
                    .noneMatch(authority -> "ROLE_CUSTOMER".equals(authority.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Customer session required");
        }
        return identities.find("cognito",
                token.getToken().getIssuer().toString(),
                token.getToken().getSubject())
            .filter(account -> "ACTIVE".equals(account.status()) && "CUSTOMER".equals(account.role()))
            .map(CustomerIdentityStore.CustomerAccount::id)
            .orElseThrow(() -> new ResponseStatusException(
                HttpStatus.UNAUTHORIZED, "Customer account not linked"));
    }
}
