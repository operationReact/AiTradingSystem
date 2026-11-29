package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class TradingDeliveryProgressIT extends AbstractPostgresIT {
    @Autowired TradingDeliveryProgressService service;
    @Autowired JdbcClient jdbc;
    @Autowired MockMvc mvc;
    private static final String REV="a".repeat(40);
    private static final String REF="https://github.com/operationReact/AiTradingSystem/pull/2148";

    private TradingDeliveryProgressService.Ticket ticket(String id) {
        return service.snapshot().tickets().stream().filter(t->t.id().equals(id)).findFirst().orElseThrow();
    }
    private TradingDeliveryProgressService.Request request(long previous,String state,String kind,UUID key) {
        return new TradingDeliveryProgressService.Request(key,previous,1,state,kind,REF,REV,"TEST_ONLY");
    }
    private TradingDeliveryProgressService.Receipt review(String id,long previous) {
        return service.record(id,request(previous,"REVIEW","CI",UUID.randomUUID()));
    }
    private TradingDeliveryProgressService.Receipt accept(String id,long previous) {
        return service.record(id,request(previous,"VERIFIED","REVIEW",UUID.randomUUID()));
    }

    @Test void exactInventoryAndDependencyRegression() {
        var snapshot=service.snapshot();
        assertThat(snapshot.tickets()).hasSize(80);
        assertThat(snapshot.programs()).extracting(TradingDeliveryProgressService.Program::total)
            .containsExactly(50,12,12,6);
        assertThat(snapshot.tradingAuthority()).isFalse();
        assertThat(snapshot.programs()).allMatch(p->p.verified()==0);
        var first=review("P00-01",0);
        var accepted=accept("P00-01",first.sequence());
        assertThat(ticket("P00-01").status()).isEqualTo("VERIFIED");
        var second=review("P00-02",0);
        var accepted2=accept("P00-02",second.sequence());
        assertThat(ticket("P00-02").status()).isEqualTo("VERIFIED");
        var child=review("P00-03",0);
        accept("P00-03",child.sequence());
        assertThat(ticket("P00-03").status()).isEqualTo("VERIFIED");
        // Revoking a prerequisite invalidates all transitive dependents.
        service.record("P00-01",request(accepted.sequence(),"REOPENED","REVIEW",UUID.randomUUID()));
        assertThat(ticket("P00-02").status()).isEqualTo("BLOCKED");
        assertThat(ticket("P00-03").status()).isEqualTo("BLOCKED");
        assertThat(ticket("P00-02").receipt().sequence()).isEqualTo(accepted2.sequence());
    }

    @Test void idempotencyAndOwnerCheckpointIsolation() {
        var key=UUID.randomUUID();
        var input=request(0,"IN_PROGRESS","CI",key);
        var first=service.record("SH-01",input);
        assertThat(service.record("SH-01",input)).isEqualTo(first);
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_event WHERE receipt_key=:key")
            .param("key",key).query(Long.class).single()).isEqualTo(1L);
        String owner="delivery-it-owner-"+UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO owner_private_intraday_history_window
              (owner_subject,exchange,symbol_token,interval,date_from,date_through,attempted_at,status,expected_slots,present_slots)
            VALUES(:owner,'NSE','111','FIVE_MINUTE','2026-11-06','2026-11-06',now(),'SUCCEEDED',75,75)
            """).param("owner",owner).update();
        var observed=service.ownerSnapshot(owner).observations();
        assertThat(observed).filteredOn(o->o.metric().equals("HISTORY_WINDOWS_SUCCEEDED"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(1L);
        assertThat(service.ownerSnapshot(owner+"-other").observations()).allMatch(o->o.count()==0);
    }

    @Test void unauthorizedCustomerReadIsNotPublic() throws Exception {
        mvc.perform(get("/api/customer/mind/v1/delivery-progress"))
            .andExpect(status().isUnauthorized());
    }
}
