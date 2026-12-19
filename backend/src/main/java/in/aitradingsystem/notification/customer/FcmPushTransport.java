package in.aitradingsystem.notification.customer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** FCM HTTP v1 with Google ADC. Credentials and device tokens never logged. */
@Component
public class FcmPushTransport {
    private final ObjectMapper json;
    private final String project;
    private final boolean enabled;
    private GoogleCredentials credentials;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    public FcmPushTransport(ObjectMapper json,@Value("${app.notifications.fcm.project-id:}") String project,
        @Value("${app.notifications.fcm.enabled:false}") boolean enabled){this.json=json;this.project=project;this.enabled=enabled;}
    boolean available(){return enabled&&project.matches("[a-z][a-z0-9-]{3,62}");}
    record Result(String code,boolean retry,boolean revoke){}
    Result send(String token,UUID id,String title,String body){
        if(!available())return new Result("NOT_CONFIGURED",true,false);
        try{
            if(credentials==null)credentials=GoogleCredentials.getApplicationDefault().createScoped(List.of("https://www.googleapis.com/auth/firebase.messaging"));
            credentials.refreshIfExpired();
            var bearer=credentials.getAccessToken();
            if(bearer==null)return new Result("AUTH_UNAVAILABLE",true,false);
            String key=id.toString();
            var message=Map.of("message",Map.of(
                "token",token,"notification",Map.of("title",title,"body",body),
                "data",Map.of("notificationId",key),
                "android",Map.of("priority","HIGH","ttl","900s","notification",Map.of("tag",key)),
                "apns",Map.of("headers",Map.of("apns-collapse-id",key,"apns-expiration",String.valueOf(java.time.Instant.now().plusSeconds(900).getEpochSecond()))),
                "webpush",Map.of("headers",Map.of("TTL","900"),"notification",Map.of("tag",key))));
            var req=HttpRequest.newBuilder(URI.create("https://fcm.googleapis.com/v1/projects/"+project+"/messages:send"))
                .timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+bearer.getTokenValue()).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(message))).build();
            var response=http.send(req,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()==200)return new Result("SENT",false,false);
            // Do not interpret an arbitrary 404 or INVALID_ARGUMENT as token revocation.
            boolean unregistered=false;
            for(var detail:json.readTree(response.body()).path("error").path("details"))
                if("UNREGISTERED".equals(detail.path("errorCode").asText()))unregistered=true;
            if(unregistered)return new Result("UNREGISTERED",false,true);
            int status=response.statusCode();
            return new Result("HTTP_"+status,status==429||status==401||status>=500,false);
        }catch(InterruptedException e){Thread.currentThread().interrupt();return new Result("INTERRUPTED",true,false);}
        catch(Exception e){return new Result("TRANSPORT_UNCONFIRMED",true,false);}
    }
}
