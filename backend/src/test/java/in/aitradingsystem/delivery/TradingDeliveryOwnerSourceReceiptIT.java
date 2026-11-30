package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class TradingDeliveryOwnerSourceReceiptIT extends AbstractPostgresIT {
    @Autowired JdbcClient jdbc;
    @Autowired CustomerIdentityStore identities;
    @Autowired TradingDeliveryProgressService progress;
    @Autowired TradingDeliveryOwnerSourceReceiptService sources;
    private static final String OBSERVER="a".repeat(40),PRODUCER="b".repeat(40);

    private UUID room(UUID owner,String mode) {
        UUID id=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO customer_trading_room(id,user_id,name,focus,planned_budget_inr,risk_preference,mode,market_scope)
            VALUES(:id,:owner,:name,'INTRADAY',10000,'BALANCED',:mode,'EQUITY')
            """).param("id",id).param("owner",owner).param("name","Source "+id).param("mode",mode).update();
        return id;
    }
    private UUID cycle(UUID owner,UUID room) {
        UUID id=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO mind_paper_cycle(id,user_id,room_id,request_key,instrument_id,candle_interval,
                strategy_code,candle_time,candle_source,outcome,reasons,stages,backend_revision,created_at)
            VALUES(:id,:owner,:room,:key,1,'FIVE_MINUTE','SMA_TREND_VOLUME_V1',now()-interval '2 hours',
                'MARKET_CANDLE','NO_ENTRY','No qualifying entry','Research only',:revision,now()-interval '1 hour')
            """).param("id",id).param("owner",owner).param("room",room).param("key",id.toString())
            .param("revision",PRODUCER).update();
        return id;
    }
    private TradingDeliveryProgressService.Ticket ticket(String id) {
        return progress.snapshot().tickets().stream().filter(t->t.id().equals(id)).findFirst().orElseThrow();
    }

    @Test void ownerMindActivityPreservesProducerRevisionAndCannotPromoteOtherOwnerOrLiveRoom() {
        String subject="delivery-owner-"+UUID.randomUUID(),otherSubject=subject+"-other";
        UUID owner=identities.provisionVerifiedIdentity("cognito","https://issuer.example/owner-source",subject,
            "Owner",subject+"@example.test").id();
        UUID other=identities.provisionVerifiedIdentity("cognito","https://issuer.example/owner-source",otherSubject,
            "Other",otherSubject+"@example.test").id();
        cycle(other,room(other,"PAPER"));
        cycle(owner,room(owner,"LIVE"));
        assertThat(sources.capture(OBSERVER,"missing-subject")).isZero();
        sources.capture(OBSERVER,subject);
        assertThat(ticket("P06-05").receipt()).isNull();
        UUID run=cycle(owner,room(owner,"PAPER"));
        sources.capture(OBSERVER,subject);
        var receipt=ticket("P06-05").receipt();
        assertThat(receipt.state()).isEqualTo("IN_PROGRESS");
        assertThat(receipt.evidenceRef()).isEqualTo("RUN:"+run);
        assertThat(receipt.revision()).isEqualTo(OBSERVER);
        assertThat(jdbc.sql("SELECT source_revision FROM trading_delivery_source_provenance WHERE receipt_sequence=:id")
            .param("id",receipt.sequence()).query(String.class).single()).isEqualTo(PRODUCER);
        assertThat(ticket("P07-01").receipt()).isNull(); // a decision is not a fill
        assertThat(sources.capture(OBSERVER,subject)).isZero();
        var reviewed=progress.record("P06-05",new TradingDeliveryProgressService.Request(UUID.randomUUID(),
            receipt.sequence(),1,"REVIEW","CI","https://github.com/operationReact/AiTradingSystem/pull/2174",
            OBSERVER,"FIXTURE_REVIEW"));
        sources.capture(OBSERVER,subject);
        assertThat(ticket("P06-05").receipt()).isEqualTo(reviewed);
        assertThat(progress.snapshot().tradingAuthority()).isFalse();
    }

    @Test void actualPaperFillIsRecordedSeparatelyFromMindDecision() {
        String subject="delivery-fill-"+UUID.randomUUID();
        UUID owner=identities.provisionVerifiedIdentity("cognito","https://issuer.example/owner-source",subject,
            "Owner",subject+"@example.test").id();
        UUID room=room(owner,"PAPER"),fill=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO customer_paper_manual_order(id,room_id,user_id,instrument_id,exchange,trading_symbol,
                side,quantity,limit_price,fill_price,notional_paise,fees_paise,cash_after_paise,
                exchange_at,idempotency_key,payload_hash)
            VALUES(:id,:room,:owner,1,'NSE','FIXTURE','BUY',1,100,100,10000,1,10000,
                now()-interval '30 seconds',:key,:hash)
            """).param("id",fill).param("room",room).param("owner",owner)
            .param("key",fill.toString()).param("hash","c".repeat(64)).update();
        sources.capture(OBSERVER,subject);
        assertThat(ticket("P07-01").receipt().evidenceRef()).isEqualTo("RUN:"+fill);
        assertThat(ticket("P07-01").receipt().state()).isEqualTo("IN_PROGRESS");
        assertThat(ticket("P06-05").receipt()).isNull();
        assertThat(sources.capture(OBSERVER,subject)).isZero();
    }
}
