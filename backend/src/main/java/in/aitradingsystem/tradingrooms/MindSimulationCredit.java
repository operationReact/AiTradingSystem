package in.aitradingsystem.tradingrooms;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Called under the existing PAPER wallet lock and in the fill transaction.
 * No live or unmanaged room can receive this simulated credit. */
final class MindSimulationCredit {
    private MindSimulationCredit(){}
    static boolean cover(JdbcClient jdbc,UUID owner,UUID room,long net){
        if(net>=0)return true;
        return jdbc.sql("""
            INSERT INTO mind_paper_simulation_credit(id,room_id,user_id,amount_paise)
            SELECT :id,r.id,r.user_id,:amount FROM customer_trading_room r
            WHERE r.id=:room AND r.user_id=:owner AND r.mode='PAPER' AND r.archived_at IS NULL
              AND r.mind_engine IN ('EQUITY_INTRADAY','EQUITY_SWING','EQUITY_POSITIONAL','MULTIBAGGER','OPTIONS_INTRADAY','OPTIONS_POSITIONAL')
            """).param("id",UUID.randomUUID()).param("room",room).param("owner",owner)
            .param("amount",Math.negateExact(net)).update()==1;
    }
}
