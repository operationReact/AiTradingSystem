package in.aitradingsystem.tradingrooms;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Owner-specific retirement of known legacy plans without deleting any custody. */
@Service
public class MindRoomArchiveService {
    private final JdbcClient jdbc;
    public MindRoomArchiveService(JdbcClient jdbc){this.jdbc=jdbc;}
    @Transactional
    public void retireLegacy(UUID owner){
        var ids=jdbc.sql("""
            SELECT id FROM customer_trading_room WHERE user_id=:owner AND mode='PAPER'
              AND mind_engine IS NULL AND archived_at IS NULL
              AND lower(name) IN ('fno','swing trade','paper trading 1')
            ORDER BY id FOR UPDATE
            """).param("owner",owner).query(UUID.class).list();
        for(var id:ids){
            // Same wallet -> automation lock order as the basket execution worker.
            jdbc.sql("SELECT room_id FROM customer_paper_account WHERE room_id=:id AND user_id=:owner FOR UPDATE")
                .param("id",id).param("owner",owner).query(UUID.class).optional();
            jdbc.sql("SELECT room_id FROM mind_fno_paper_automation WHERE room_id=:id AND user_id=:owner FOR UPDATE")
                .param("id",id).param("owner",owner).query(UUID.class).optional();
            boolean active=jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM customer_paper_manual_position WHERE room_id=:id AND user_id=:owner AND quantity>0)
                  OR EXISTS(SELECT 1 FROM customer_paper_fno_position WHERE room_id=:id AND user_id=:owner AND quantity>0)
                  OR EXISTS(SELECT 1 FROM mind_option_paper_basket WHERE room_id=:id AND user_id=:owner AND closed_at IS NULL)
                  OR EXISTS(SELECT 1 FROM mind_live_paper_trade WHERE room_id=:id AND user_id=:owner AND exit_at IS NULL)
                  OR EXISTS(SELECT 1 FROM customer_paper_account WHERE room_id=:id AND user_id=:owner AND (reserved_cash_paise>0 OR option_debt_paise>0))
                  OR EXISTS(SELECT 1 FROM mind_fno_paper_automation WHERE room_id=:id AND user_id=:owner AND lease_until>NOW())
                """).param("id",id).param("owner",owner).query(Boolean.class).single();
            if(active)continue;
            jdbc.sql("UPDATE customer_paper_account SET halted=TRUE,ledger_version=ledger_version+1,updated_at=NOW() WHERE room_id=:id AND user_id=:owner")
                .param("id",id).param("owner",owner).update();
            jdbc.sql("UPDATE mind_fno_paper_automation SET enabled=FALSE,entries_paused=TRUE,lease_until=NULL,updated_at=NOW() WHERE room_id=:id AND user_id=:owner")
                .param("id",id).param("owner",owner).update();
            jdbc.sql("UPDATE customer_trading_room SET archived_at=NOW(),updated_at=NOW() WHERE id=:id AND user_id=:owner AND mode='PAPER'")
                .param("id",id).param("owner",owner).update();
        }
    }
}
