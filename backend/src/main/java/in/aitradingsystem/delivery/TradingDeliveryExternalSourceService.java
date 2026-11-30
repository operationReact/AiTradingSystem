package in.aitradingsystem.delivery;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Internal validated-provider sink; no public ingestion or acceptance mutation. */
@Service
public class TradingDeliveryExternalSourceService {
    private final JdbcClient jdbc;
    private final TradingDeliverySourceReceiptService receipts;
    public TradingDeliveryExternalSourceService(JdbcClient jdbc,TradingDeliverySourceReceiptService receipts) {
        this.jdbc=jdbc;this.receipts=receipts;
    }
    @Transactional
    public boolean record(String kind,String ref,String revision,Instant at,int attempt) {
        boolean pr="GITHUB_MERGED_PR".equals(kind);
        if(!pr && !"GITHUB_CI".equals(kind) && !"GITHUB_DEPLOYMENT_WORKFLOW".equals(kind))
            throw new IllegalArgumentException("Unsupported delivery source");
        String pattern=pr?"pull/[0-9]{1,12}":"actions/runs/[0-9]{1,16}";
        if(ref==null || !ref.matches("https://github\\.com/operationReact/AiTradingSystem/"+pattern)
                || revision==null || !revision.matches("[0-9a-f]{40}") || at==null
                || at.isAfter(Instant.now()) || attempt<1) throw new IllegalArgumentException("Invalid delivery source");
        UUID id=UUID.nameUUIDFromBytes((kind+":"+ref+":"+revision+":"+attempt).getBytes(StandardCharsets.UTF_8));
        jdbc.sql("SELECT id FROM trading_delivery_write_lock WHERE id=1 FOR UPDATE").query(Integer.class).single();
        int inserted=jdbc.sql("""
            INSERT INTO trading_delivery_external_source(source_id,ticket_id,definition_version,source_kind,evidence_ref,revision,source_recorded_at)
            SELECT :id,ticket_id,definition_version,:kind,:ref,:revision,:at FROM trading_delivery_ticket WHERE ticket_id='SH-06'
            ON CONFLICT (source_id) DO NOTHING
            """).param("id",id).param("kind",kind).param("ref",ref).param("revision",revision)
            .param("at",java.sql.Timestamp.from(at)).update();
        if(inserted==0) {
            long matching=jdbc.sql("SELECT count(*) FROM trading_delivery_external_source WHERE source_id=:id AND source_recorded_at=:at")
                .param("id",id).param("at",java.sql.Timestamp.from(at)).query(Long.class).single();
            if(matching!=1) throw new IllegalStateException("Conflicting delivery source replay");
            return false;
        }
        receipts.externalSource("SH-06",id,at,ref,revision,"github-provider-v1","AUTO_GITHUB_SOURCE_OBSERVED");
        return true;
    }
}
