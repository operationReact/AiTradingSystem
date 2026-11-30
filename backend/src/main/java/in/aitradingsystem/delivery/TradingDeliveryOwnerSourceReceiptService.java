package in.aitradingsystem.delivery;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Opaque source references for the configured delivery owner only. No prices,
 * account values, credentials, certification or trading permission are copied. */
@Service
public class TradingDeliveryOwnerSourceReceiptService {
    private final JdbcClient jdbc;
    private final TradingDeliverySourceReceiptService receipts;
    public TradingDeliveryOwnerSourceReceiptService(JdbcClient jdbc,TradingDeliverySourceReceiptService receipts) {
        this.jdbc=jdbc;this.receipts=receipts;
    }
    private record Source(UUID id,Instant at,String revision) {}

    @Transactional
    public int capture(String revision,String subject) {
        if(revision==null || !revision.matches("[0-9a-f]{40}") || subject==null || subject.isBlank()) return 0;
        var owners=jdbc.sql("""
            SELECT DISTINCT u.id FROM app_auth_identity i JOIN app_user u ON u.id=i.user_id
            WHERE i.provider='cognito' AND i.subject=:subject AND u.status='ACTIVE' AND u.role='CUSTOMER'
            """).param("subject",subject).query(UUID.class).list();
        if(owners.size()!=1) return 0;
        UUID owner=owners.getFirst();
        jdbc.sql("SELECT id FROM trading_delivery_write_lock WHERE id=1 FOR UPDATE").query(Integer.class).single();
        int emitted=0;
        for(String[] row:List.of(new String[]{"INTRADAY","P06-05","P07-01"},
                new String[]{"SWING","SW-07","SW-08"},new String[]{"LONG_TERM","LT-05","LT-06"})) {
            var cycle=jdbc.sql("""
                SELECT c.id,c.created_at,c.backend_revision FROM mind_paper_cycle c
                JOIN customer_trading_room r ON r.id=c.room_id AND r.user_id=c.user_id
                WHERE c.user_id=:owner AND r.mode='PAPER' AND r.market_scope='EQUITY' AND r.focus=:focus
                  AND c.outcome IN ('FILLED','NO_ENTRY','REJECTED_BY_GATE') AND c.candle_time IS NOT NULL
                  AND c.candle_source IS NOT NULL AND c.backend_revision ~ '^[0-9a-f]{40}$'
                  AND c.created_at<=clock_timestamp()
                ORDER BY c.created_at DESC,c.id LIMIT 1
                """).param("owner",owner).param("focus",row[0])
                .query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),rs.getString(3))).optional();
            if(cycle.isPresent()) emitted+=emit(row[1],cycle.get(),revision,"owner-mind-cycle-v1","AUTO_OWNER_MIND_DECISION_OBSERVED");
            var fill=jdbc.sql("""
                SELECT o.id,o.created_at FROM customer_paper_manual_order o
                JOIN customer_trading_room r ON r.id=o.room_id AND r.user_id=o.user_id
                WHERE o.user_id=:owner AND r.mode='PAPER' AND r.market_scope='EQUITY' AND r.focus=:focus
                  AND o.created_at<=clock_timestamp() AND o.exchange_at<=o.created_at
                ORDER BY o.created_at DESC,o.id LIMIT 1
                """).param("owner",owner).param("focus",row[0])
                .query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),null)).optional();
            if(fill.isPresent()) emitted+=emit(row[2],fill.get(),revision,"owner-paper-fill-v1","AUTO_OWNER_PAPER_FILL_OBSERVED");
        }
        var fnoFill=jdbc.sql("""
            SELECT o.id,o.created_at FROM customer_paper_fno_order o
            JOIN customer_trading_room r ON r.id=o.room_id AND r.user_id=o.user_id
            WHERE o.user_id=:owner AND r.mode='PAPER' AND r.market_scope='FNO'
              AND r.focus IN ('INTRADAY','SWING') AND o.created_at<=clock_timestamp()
              AND o.exchange_at<=o.created_at AND o.observed_at<=o.created_at
            ORDER BY o.created_at DESC,o.id LIMIT 1
            """).param("owner",owner)
            .query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),null)).optional();
        if(fnoFill.isPresent()) emitted+=emit("FO-08",fnoFill.get(),revision,"owner-fno-paper-fill-v1","AUTO_OWNER_FNO_PAPER_FILL_OBSERVED");
        // A persisted model response is analysis activity, never independent
        // NEWS_IMPACT strategy certification or verified issuer identity.
        var analysis=jdbc.sql("""
            SELECT a.id,a.generated_at FROM news_ai_evidence a
            JOIN news_item n ON n.id=a.news_id JOIN news_source_policy p ON p.source_id=n.source
            WHERE upper(a.provider)='GEMINI' AND length(btrim(a.provider_request_id))>0
              AND a.request_fingerprint ~ '^[0-9a-f]{64}$' AND a.response_fingerprint ~ '^[0-9a-f]{64}$'
              AND a.prompt_hash ~ '^[0-9a-f]{64}$' AND a.source_available_at<=a.generated_at
              AND a.generated_at<=clock_timestamp() AND p.license_state='APPROVED'
              AND p.permitted_uses @> ARRAY['RETAIN','NLP_TRANSFER','DISPLAY']::text[]
              AND p.effective_from<=a.generated_at AND (p.effective_to IS NULL OR p.effective_to>clock_timestamp())
              AND n.fetched_at>=clock_timestamp()-p.content_ttl_days*interval '1 day'
            ORDER BY a.generated_at DESC,a.id LIMIT 1
            """).query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),null)).optional();
        if(analysis.isPresent()) emitted+=emit("P04-03",analysis.get(),revision,"gemini-analysis-v1","AUTO_GEMINI_ANALYSIS_OBSERVED");
        // Hosting is just one broker-readiness prerequisite. Never infer a
        // connected account or complete LIVE readiness from this attestation.
        var hosting=jdbc.sql("""
            SELECT id,attested_at FROM live_equity_hosting_attestation
            WHERE revoked_at IS NULL AND attested_at<=clock_timestamp() AND expires_at>clock_timestamp()
            ORDER BY attested_at DESC,id LIMIT 1
            """).query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),null)).optional();
        if(hosting.isPresent()) emitted+=emit("P08-01",hosting.get(),revision,"hosting-prerequisite-v1","AUTO_HOSTING_PREREQUISITE_OBSERVED");
        return emitted;
    }

    private int emit(String ticket,Source source,String revision,String adapter,String reason) {
        return receipts.ownerSource(ticket,source.id(),source.at(),revision,source.revision(),adapter,reason);
    }
}
