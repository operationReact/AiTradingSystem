package in.aitradingsystem.security;

import in.aitradingsystem.user.CustomerIdentityStore.CustomerAccount;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Optional, explicitly reviewed deployment binding for one verified owner.
 * Never derives ADMIN from email, broker ownership, JWT groups, account count,
 * or user-provided request parameters. Disabled by default; no grant is seeded.
 * Host configuration must be set only through the existing authorized
 * identity-management and deployment process after independent owner verification.
 */
@Component
public final class VerifiedOwnerRolePolicy {
    private final boolean enabled;
    private final String issuer;
    private final String subject;
    private final UUID userId;

    public VerifiedOwnerRolePolicy(
            @Value("${app.security.owner-admin.enabled:false}") boolean enabled,
            @Value("${app.security.owner-admin.issuer:}") String issuer,
            @Value("${app.security.owner-admin.subject:}") String subject,
            @Value("${app.security.owner-admin.user-id:}") String userId) {
        this.enabled=enabled;
        this.issuer=issuer;
        this.subject=subject;
        UUID parsed=null;
        if(userId!=null&&!userId.isBlank()){
            try{parsed=UUID.fromString(userId);}catch(IllegalArgumentException ignored){}
        }
        this.userId=parsed;
        if(enabled&&(issuer==null||issuer.isBlank()||subject==null||subject.isBlank()||parsed==null))
            throw new IllegalArgumentException("Incomplete independently verified owner ADMIN binding");
    }

    public boolean grantsAdditionalAdmin(CustomerAccount account,String authenticatedIssuer,String authenticatedSubject){
        return enabled&&account!=null&&"ACTIVE".equals(account.status())&&"CUSTOMER".equals(account.role())
                &&userId.equals(account.id())&&issuer.equals(authenticatedIssuer)&&subject.equals(authenticatedSubject);
    }
}
