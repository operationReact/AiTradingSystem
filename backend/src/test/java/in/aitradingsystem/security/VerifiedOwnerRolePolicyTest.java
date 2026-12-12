package in.aitradingsystem.security;

import in.aitradingsystem.user.CustomerIdentityStore;
import in.aitradingsystem.user.CustomerIdentityStore.CustomerAccount;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VerifiedOwnerRolePolicyTest {
    private static final String ISSUER="https://example.invalid/verified-pool";
    private static final String SUBJECT="verified-owner-fixture";
    private static final UUID ID=UUID.fromString("a1d1d111-1111-4111-8111-111111111111");
    private final CustomerAccount owner=new CustomerAccount(ID,"ACTIVE","CUSTOMER","Fixture","owner@example.invalid");

    @Test void disabledByDefaultCannotGrantAdmin(){
        var policy=new VerifiedOwnerRolePolicy(false,"","","");
        assertFalse(policy.grantsAdditionalAdmin(owner,ISSUER,SUBJECT));
    }

    @Test void allThreeIdentityBindingsAndActiveCustomerMustMatch(){
        var policy=new VerifiedOwnerRolePolicy(true,ISSUER,SUBJECT,ID.toString());
        assertTrue(policy.grantsAdditionalAdmin(owner,ISSUER,SUBJECT));
        assertFalse(policy.grantsAdditionalAdmin(owner,ISSUER,"other"));
        assertFalse(policy.grantsAdditionalAdmin(owner,"https://other.invalid",SUBJECT));
        assertFalse(policy.grantsAdditionalAdmin(new CustomerAccount(UUID.randomUUID(),"ACTIVE","CUSTOMER","Fixture",owner.email()),ISSUER,SUBJECT));
        assertFalse(policy.grantsAdditionalAdmin(new CustomerAccount(ID,"DISABLED","CUSTOMER","Fixture",owner.email()),ISSUER,SUBJECT));
        assertFalse(policy.grantsAdditionalAdmin(new CustomerAccount(ID,"ACTIVE","VIEWER","Fixture",owner.email()),ISSUER,SUBJECT));
        assertFalse(policy.grantsAdditionalAdmin(null,ISSUER,SUBJECT));
    }

    @Test void incompleteEnabledConfigurationFailsClosed(){
        assertThrows(IllegalArgumentException.class,()->new VerifiedOwnerRolePolicy(true,ISSUER,SUBJECT,"invalid"));
        assertThrows(IllegalArgumentException.class,()->new VerifiedOwnerRolePolicy(true,ISSUER,"",ID.toString()));
        assertThrows(IllegalArgumentException.class,()->new VerifiedOwnerRolePolicy(true,"",SUBJECT,ID.toString()));
    }

    @Test void verifiedOwnerRetainsCustomerAndUnboundUserDoesNotGainAdmin(){
        var identities=mock(CustomerIdentityStore.class);
        var jwt=Jwt.withTokenValue("test-fixture-not-a-token").header("alg","RS256")
                .issuer(ISSUER).subject(SUBJECT).claim("cognito:groups",java.util.List.of("ADMIN")).build();
        var policy=new VerifiedOwnerRolePolicy(true,ISSUER,SUBJECT,ID.toString());
        var converter=new CognitoJwtAuthenticationConverter(identities,policy);
        when(identities.find("cognito",ISSUER,SUBJECT)).thenReturn(Optional.of(owner));
        assertEquals(Set.of("ROLE_CUSTOMER","ROLE_ADMIN"),authorities(converter,jwt));
        var disabled=new CognitoJwtAuthenticationConverter(identities,new VerifiedOwnerRolePolicy(false,"","",""));
        assertEquals(Set.of("ROLE_CUSTOMER"),authorities(disabled,jwt));
        when(identities.find("cognito",ISSUER,SUBJECT)).thenReturn(Optional.empty());
        assertTrue(authorities(converter,jwt).isEmpty());
        when(identities.find("cognito",ISSUER,SUBJECT)).thenReturn(Optional.of(
                new CustomerAccount(ID,"DISABLED","CUSTOMER","Fixture",owner.email())));
        assertTrue(authorities(converter,jwt).isEmpty());
    }

    private static Set<String> authorities(CognitoJwtAuthenticationConverter converter,Jwt jwt){
        return converter.convert(jwt).getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }
}
