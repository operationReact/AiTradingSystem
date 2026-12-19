package in.aitradingsystem.notification.customer;

import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.UserAccountStore;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;

class CustomerNotificationServiceIT extends AbstractPostgresIT {
    @Autowired CustomerNotificationService service;
    @Autowired UserAccountStore users;
    @Autowired JdbcClient jdbc;
    UUID user(){
        String suffix=UUID.randomUUID().toString();
        return users.createUser("notification-"+suffix,"Customer",suffix+"@example.test","test").id();
    }
    @Test void emptyOrExistingSourcesCanBeProjectedIdempotently(){
        var calendar=org.mockito.Mockito.mock(in.aitradingsystem.marketdata.MarketSessionCalendar.class);
        var now=java.time.Instant.parse("2026-12-18T11:00:00Z");
        org.mockito.Mockito.when(calendar.isInsideFnoSession(now)).thenReturn(true);
        var projector=new CustomerNotificationProjector(jdbc,java.time.Clock.fixed(now,java.time.ZoneOffset.UTC),calendar,"nonexistent-test-owner");
        projector.project();
        projector.project();
    }
    @Test void ownerScopeReadAndSearch(){
        UUID a=user(),b=user(),id=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO customer_notification(id,user_id,dedupe_key,engine,kind,title,message,occurred_at)
            VALUES(:id,:a,'test','OPTIONS_INTRADAY','ENTRY','Options position opened','NIFTY virtual entry',now())
            """).param("id",id).param("a",a).update();
        assertThat(service.list(a,"nifty","OPTIONS_INTRADAY",true,0).items()).hasSize(1);
        assertThat(service.list(b,"","",false,0).items()).isEmpty();
        assertThatThrownBy(()->service.detail(b,id)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->service.read(b,id)).isInstanceOf(ResponseStatusException.class);
        service.read(a,id);
        assertThat(service.list(a,"","",true,0).unread()).isZero();
        assertThat(service.detail(a,id).read()).isTrue();
    }
    @Test void optInAndTokenRotationCannotLeakPreviousInbox(){
        UUID a=user(),b=user();
        assertThat(service.settings(a).pushEnabled()).isFalse();
        assertThat(service.save(a,new CustomerNotificationService.Settings(true,false,List.of("OPTIONS_INTRADAY"),List.of("EXIT"))).kinds()).containsExactly("EXIT");
        String token="token:"+UUID.randomUUID();
        UUID first=service.register(a,token,"ANDROID").id();
        assertThat(service.register(a,token,"ANDROID").id()).isEqualTo(first);
        UUID second=service.register(b,token,"ANDROID").id();
        assertThat(second).isNotEqualTo(first);
        service.revoke(a,second);
        assertThat(jdbc.sql("SELECT revoked_at IS NULL FROM customer_push_device WHERE id=:id").param("id",second).query(Boolean.class).single()).isTrue();
        service.revoke(b,second);
        assertThat(jdbc.sql("SELECT revoked_at IS NOT NULL FROM customer_push_device WHERE id=:id").param("id",second).query(Boolean.class).single()).isTrue();
    }
}
