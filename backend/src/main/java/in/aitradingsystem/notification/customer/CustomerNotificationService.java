package in.aitradingsystem.notification.customer;

import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerNotificationService {
    public static final List<String> ENGINES=List.of("EQUITY_INTRADAY","EQUITY_SWING","EQUITY_POSITIONAL","OPTIONS_INTRADAY","OPTIONS_POSITIONAL","FUTURES_INTRADAY","FUTURES_POSITIONAL","MULTIBAGGER","SYSTEM");
    public static final List<String> KINDS=List.of("OPPORTUNITY","ENTRY","ADJUST","EXIT","MARKET","SYSTEM","DAILY");
    private static final List<String> DEFAULT_KINDS=List.of("ENTRY","ADJUST","EXIT","SYSTEM","DAILY");
    private final JdbcClient jdbc;
    public CustomerNotificationService(JdbcClient jdbc){this.jdbc=jdbc;}
    public record Item(UUID id,String engine,String kind,String title,String message,Instant occurredAt,boolean read,UUID roomId,String entityId,String symbol,String strategy,Instant sourceAt){}
    public record Page(List<Item> items,long unread){}
    public record Settings(boolean pushEnabled,boolean detailEnabled,List<String> engines,List<String> kinds){}
    public record Device(UUID id){}
    private static final String SELECT="SELECT id,engine,kind,title,message,occurred_at,read_at IS NOT NULL,room_id,entity_id,symbol,strategy,source_at FROM customer_notification ";
    private static Item item(java.sql.ResultSet rs,int i)throws java.sql.SQLException{
        return new Item(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getTimestamp(6).toInstant(),rs.getBoolean(7),rs.getObject(8,UUID.class),rs.getString(9),rs.getString(10),rs.getString(11),rs.getTimestamp(12)==null?null:rs.getTimestamp(12).toInstant());
    }
    public Page list(UUID user,String search,String engine,boolean unread,int offset){
        if(offset<0||offset>100000||search.length()>100||(!engine.isEmpty()&&!ENGINES.contains(engine)))throw bad();
        var items=jdbc.sql(SELECT+"""
            WHERE user_id=:user AND (:engine='' OR engine=:engine) AND (NOT :unread OR read_at IS NULL)
              AND (:search='' OR strpos(lower(title||' '||message||' '||COALESCE(symbol,'')||' '||COALESCE(strategy,'')),lower(:search))>0)
            ORDER BY occurred_at DESC,id DESC LIMIT 50 OFFSET :offset
            """).param("user",user).param("engine",engine).param("unread",unread).param("search",search).param("offset",offset).query(CustomerNotificationService::item).list();
        return new Page(items,jdbc.sql("SELECT count(*) FROM customer_notification WHERE user_id=:user AND read_at IS NULL").param("user",user).query(Long.class).single());
    }
    public Item detail(UUID user,UUID id){
        return jdbc.sql(SELECT+" WHERE user_id=:user AND id=:id").param("user",user).param("id",id).query(CustomerNotificationService::item).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    public void read(UUID user,UUID id){
        if(jdbc.sql("UPDATE customer_notification SET read_at=COALESCE(read_at,now()) WHERE user_id=:user AND id=:id").param("user",user).param("id",id).update()!=1)throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    public void readAll(UUID user){jdbc.sql("UPDATE customer_notification SET read_at=now() WHERE user_id=:user AND read_at IS NULL").param("user",user).update();}
    public record DeliveryStatus(boolean configured,long registeredDevices,long providerAccepted,long failed,long pending){}
    public DeliveryStatus deliveryStatus(UUID user,boolean configured){
        long devices=jdbc.sql("SELECT count(*) FROM customer_push_device WHERE user_id=:user AND revoked_at IS NULL AND refreshed_at>=now()-interval '30 days'").param("user",user).query(Long.class).single();
        return jdbc.sql("""
            SELECT count(*) FILTER(WHERE q.status='SENT'),count(*) FILTER(WHERE q.status='FAILED'),
              count(*) FILTER(WHERE q.status IN ('PENDING','SENDING'))
            FROM customer_push_delivery q JOIN customer_notification n ON n.id=q.notification_id
            WHERE n.user_id=:user AND n.created_at>=now()-interval '24 hours'
            """).param("user",user).query((rs,i)->new DeliveryStatus(configured,devices,rs.getLong(1),rs.getLong(2),rs.getLong(3))).single();
    }

    public Settings settings(UUID user){
        return jdbc.sql("SELECT push_enabled,detail_enabled,engines,kinds FROM customer_notification_setting WHERE user_id=:user").param("user",user)
            .query((rs,i)->new Settings(rs.getBoolean(1),rs.getBoolean(2),Arrays.asList((String[])rs.getArray(3).getArray()),Arrays.asList((String[])rs.getArray(4).getArray()))).optional()
            .orElse(new Settings(false,false,ENGINES,DEFAULT_KINDS));
    }
    public Settings save(UUID user,Settings s){
        if(s==null||s.engines()==null||s.kinds()==null||s.engines().size()>ENGINES.size()||s.kinds().size()>KINDS.size()||!ENGINES.containsAll(s.engines())||!KINDS.containsAll(s.kinds()))throw bad();
        jdbc.sql("""
            INSERT INTO customer_notification_setting(user_id,push_enabled,detail_enabled,engines,kinds)
            VALUES(:user,:push,:detail,string_to_array(:engines,','),string_to_array(:kinds,','))
            ON CONFLICT(user_id) DO UPDATE SET push_enabled=excluded.push_enabled,detail_enabled=excluded.detail_enabled,engines=excluded.engines,kinds=excluded.kinds,updated_at=now()
            """).param("user",user).param("push",s.pushEnabled()).param("detail",s.detailEnabled()).param("engines",String.join(",",s.engines())).param("kinds",String.join(",",s.kinds())).update();
        return settings(user);
    }
    @Transactional
    public Device register(UUID user,String token,String platform){
        if(token==null||token.length()<20||token.length()>4096||!token.matches("[A-Za-z0-9_:.\\-]+")||platform==null||!Set.of("ANDROID","IOS","WEB").contains(platform))throw bad();
        // A token belongs to exactly one signed-in account. A new owner receives a new
        // device ID, so queued notifications cannot follow a reused installation.
        jdbc.sql("DELETE FROM customer_push_device WHERE token=:token AND user_id<>:user").param("token",token).param("user",user).update();
        return jdbc.sql("""
            INSERT INTO customer_push_device(user_id,token,platform) VALUES(:user,:token,:platform)
            ON CONFLICT(token) DO UPDATE SET platform=excluded.platform,
              registered_at=CASE WHEN customer_push_device.revoked_at IS NOT NULL THEN now() ELSE customer_push_device.registered_at END,
              refreshed_at=now(),revoked_at=NULL WHERE customer_push_device.user_id=excluded.user_id RETURNING id
            """).param("user",user).param("token",token).param("platform",platform).query((rs,i)->new Device(rs.getObject(1,UUID.class))).optional().orElseThrow(()->new ResponseStatusException(HttpStatus.CONFLICT));
    }
    public void revoke(UUID user,UUID id){jdbc.sql("UPDATE customer_push_device SET revoked_at=now() WHERE id=:id AND user_id=:user").param("id",id).param("user",user).update();}
    private static ResponseStatusException bad(){return new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid notification request");}
}
