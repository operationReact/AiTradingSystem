package in.aitradingsystem.notification.customer;

import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Claim with exact lease; network calls never hold trading/notification DB locks.
 * At-least-once delivery if the provider outcome is unknown; stable OS tags collapse repeats. */
@Component
public class CustomerPushDispatcher {
    private final JdbcClient jdbc;
    private final FcmPushTransport transport;
    public CustomerPushDispatcher(JdbcClient jdbc,FcmPushTransport transport){this.jdbc=jdbc;this.transport=transport;}
    record Claim(UUID notification,UUID device,UUID lease,int attempts){}
    record Payload(String token,String title,String body,boolean details){}
    void dispatch(){
        // Never send old notifications after first enabling push or registering a device.
        if(!transport.available())return;
        jdbc.sql("""
            WITH ranked AS (
              SELECT n.*,row_number() OVER(PARTITION BY n.user_id,n.kind,floor(extract(epoch FROM n.occurred_at)/900) ORDER BY n.occurred_at,n.id) rn
              FROM customer_notification n WHERE n.occurred_at>=now()-interval '15 minutes' AND n.created_at>=now()-interval '15 minutes'
            )
            INSERT INTO customer_push_delivery(notification_id,device_id)
            SELECT n.id,d.id FROM ranked n JOIN customer_notification_setting s ON s.user_id=n.user_id
              JOIN customer_push_device d ON d.user_id=n.user_id JOIN app_user u ON u.id=n.user_id
            WHERE s.push_enabled AND n.engine=ANY(s.engines) AND n.kind=ANY(s.kinds)
              AND d.revoked_at IS NULL AND d.refreshed_at>=now()-interval '30 days' AND u.status='ACTIVE'
              AND n.occurred_at>=d.registered_at AND n.created_at>=s.updated_at
              AND (n.kind NOT IN ('OPPORTUNITY','MARKET') OR (n.rn<=3 AND n.occurred_at>=now()-interval '2 minutes'))
            ON CONFLICT DO NOTHING
            """).update();
        jdbc.sql("""
            UPDATE customer_push_delivery q SET status='SUPPRESSED',lease=NULL,lease_until=NULL,last_code='EXPIRED'
            FROM customer_notification n WHERE n.id=q.notification_id AND q.status IN ('PENDING','SENDING')
              AND n.occurred_at<now()-interval '15 minutes' AND (q.lease_until IS NULL OR q.lease_until<now())
            """).update();
        var claims=jdbc.sql("""
            WITH next AS (
              SELECT notification_id,device_id FROM customer_push_delivery
              WHERE status IN ('PENDING','SENDING') AND next_try_at<=now() AND (lease_until IS NULL OR lease_until<now())
                AND attempts<5 ORDER BY next_try_at LIMIT 8 FOR UPDATE SKIP LOCKED
            ) UPDATE customer_push_delivery q SET status='SENDING',attempts=attempts+1,lease=gen_random_uuid(),lease_until=now()+interval '3 minutes'
            FROM next WHERE q.notification_id=next.notification_id AND q.device_id=next.device_id
            RETURNING q.notification_id,q.device_id,q.lease,q.attempts
            """).query((rs,i)->new Claim(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),rs.getInt(4))).list();
        for(var c:claims)send(c);
        jdbc.sql("UPDATE customer_push_delivery SET status='FAILED',last_code='RETRY_LIMIT',lease=NULL,lease_until=NULL WHERE status='SENDING' AND attempts>=5 AND lease_until<now()").update();
    }
    private void send(Claim c){
        var payload=jdbc.sql("""
            SELECT d.token,n.title,n.message,s.detail_enabled
            FROM customer_push_delivery q JOIN customer_notification n ON n.id=q.notification_id
              JOIN customer_push_device d ON d.id=q.device_id AND d.user_id=n.user_id
              JOIN customer_notification_setting s ON s.user_id=n.user_id JOIN app_user u ON u.id=n.user_id
            WHERE q.notification_id=:id AND q.device_id=:device AND q.lease=:lease AND q.lease_until>now()
              AND d.revoked_at IS NULL AND d.refreshed_at>=now()-interval '30 days' AND s.push_enabled AND u.status='ACTIVE'
              AND n.engine=ANY(s.engines) AND n.kind=ANY(s.kinds) AND n.occurred_at>=d.registered_at
              AND n.created_at>=s.updated_at AND n.occurred_at>=now()-interval '15 minutes'
              AND (n.kind NOT IN ('OPPORTUNITY','MARKET') OR n.occurred_at>=now()-interval '2 minutes')
            """).param("id",c.notification()).param("device",c.device()).param("lease",c.lease())
            .query((rs,i)->new Payload(rs.getString(1),rs.getString(2),rs.getString(3),rs.getBoolean(4))).optional();
        if(payload.isEmpty()){finish(c,"SUPPRESSED","PREFERENCE_OR_DEVICE_CHANGED");return;}
        var p=payload.get();
        var result=transport.send(p.token(),c.notification(),p.details()?p.title():"MintTick update",p.details()?p.body():"Open MintTick to view your notification.");
        if(result.revoke()){
            jdbc.sql("UPDATE customer_push_device SET revoked_at=now() WHERE id=:id AND token=:token").param("id",c.device()).param("token",p.token()).update();
        }
        finish(c,"SENT".equals(result.code())?"SENT":result.retry()&&c.attempts()<5?"PENDING":"FAILED",result.code());
    }
    private void finish(Claim c,String status,String code){
        jdbc.sql("""
            UPDATE customer_push_delivery SET status=:status,last_code=:code,lease=NULL,lease_until=NULL,
              next_try_at=now()+make_interval(secs=>:delay)
            WHERE notification_id=:id AND device_id=:device AND lease=:lease
            """).param("status",status).param("code",code).param("delay",Math.min(300,30*c.attempts())).param("id",c.notification()).param("device",c.device()).param("lease",c.lease()).update();
    }
}
