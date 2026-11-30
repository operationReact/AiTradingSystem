package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.CustomerIdentityStore;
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
    @Autowired CustomerIdentityStore identities;
    @Autowired TradingDeliveryObservationService observations;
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
        assertThat(snapshot.tickets()).hasSize(93);
        assertThat(snapshot.programs()).extracting(TradingDeliveryProgressService.Program::total)
            .containsExactly(50,12,12,10,9);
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

    @Test void prerequisiteReacceptedAfterReviewRequiresFreshReview() {
        var prerequisiteReview=review("SH-01",0);
        var prerequisiteAccepted=accept("SH-01",prerequisiteReview.sequence());
        var childReview=review("SH-02",0);

        var reopened=service.record("SH-01",request(prerequisiteAccepted.sequence(),
            "REOPENED","REVIEW",UUID.randomUUID()));
        var newReview=review("SH-01",reopened.sequence());
        accept("SH-01",newReview.sequence());

        assertThatThrownBy(() -> accept("SH-02",childReview.sequence()))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("fresh review required");
        assertThat(ticket("SH-02").receipt().sequence()).isEqualTo(childReview.sequence());
        assertThat(ticket("SH-02").status()).isEqualTo("REVIEW");

        var refreshed=review("SH-02",childReview.sequence());
        accept("SH-02",refreshed.sequence());
        assertThat(ticket("SH-02").status()).isEqualTo("VERIFIED");
    }

    @Test void idempotencyAndOwnerCheckpointIsolation() {
        var key=UUID.randomUUID();
        var input=request(0,"IN_PROGRESS","CI",key);
        var first=service.record("SH-01",input);
        assertThat(service.record("SH-01",input)).isEqualTo(first);
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_event WHERE receipt_key=:key")
            .param("key",key).query(Long.class).single()).isEqualTo(1L);
        String owner="delivery-it-owner-"+UUID.randomUUID();
        var customer=identities.provisionVerifiedIdentity("cognito","https://issuer.example/delivery-it",owner,"Delivery fixture",owner+"@example.test");
        jdbc.sql("""
            INSERT INTO owner_private_intraday_history_window
              (owner_subject,exchange,symbol_token,interval,date_from,date_through,attempted_at,status,expected_slots,present_slots)
            VALUES(:owner,'NSE','111','FIVE_MINUTE','2026-11-06','2026-11-06',now(),'SUCCEEDED',75,75)
            """).param("owner",owner).update();
        assertThat(observations.capture(owner)).isTrue();
        var observed=service.ownerSnapshot(owner,customer.id()).observations();
        assertThat(observed).filteredOn(o->o.metric().equals("HISTORY_WINDOWS_SUCCEEDED"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(1L);
        assertThat(service.ownerSnapshot(owner,UUID.randomUUID()).observations()).isEmpty();
        assertThat(service.ownerSnapshot(owner+"-other",customer.id()).observations()).isEmpty();
        assertThat(observed).anyMatch(o->o.program().equals("SWING") && o.metric().equals("NSE_DAILY_BACKFILL_ATTEMPTS_SUCCEEDED"));
        assertThat(observed).anyMatch(o->o.program().equals("FNO") && o.metric().equals("STORED_OHLCV_OI_SESSION_ROWS"));
        assertThat(observed).anyMatch(o->o.program().equals("LONG_TERM") && o.metric().equals("MIND_PAPER_CYCLES"));
        jdbc.sql("UPDATE trading_delivery_observation SET observed_at=now()-interval '20 minutes' WHERE owner_subject=:subject")
            .param("subject",owner).update();
        assertThat(service.ownerSnapshot(owner,customer.id()).observations())
            .allMatch(o->o.count()==null && "STALE".equals(o.state()));
    }

    @Test void unauthorizedCustomerReadIsNotPublic() throws Exception {
        mvc.perform(get("/api/customer/mind/v1/delivery-progress"))
            .andExpect(status().isUnauthorized());
    }
}
