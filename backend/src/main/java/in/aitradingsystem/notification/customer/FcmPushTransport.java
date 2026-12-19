package in.aitradingsystem.notification.customer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.ParameterType;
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
    private final boolean useSsm;
    static final String SSM_PARAMETER = "/minttick/prod/notifications/fcm-service-account-json";
    private static final List<String> SCOPES = List.of("https://www.googleapis.com/auth/firebase.messaging");
    private GoogleCredentials credentials;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    public FcmPushTransport(ObjectMapper json,@Value("${app.notifications.fcm.project-id:}") String project,
        @Value("${app.notifications.fcm.enabled:false}") boolean enabled,
        @Value("${app.notifications.fcm.ssm-enabled:false}") boolean useSsm){this.json=json;this.project=project;this.enabled=enabled;this.useSsm=useSsm;}
    boolean available(){return enabled&&project.matches("[a-z][a-z0-9-]{3,62}");}
    private GoogleCredentials loadCredentials() throws IOException {
        if (!useSsm) return GoogleCredentials.getApplicationDefault().createScoped(SCOPES);
        try (SsmClient client = SsmClient.builder().region(Region.AP_SOUTH_1)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10))).build()) {
            return readSsmCredentials(client, json, project);
        }
    }
    static GoogleCredentials readSsmCredentials(SsmClient client, ObjectMapper json, String project) throws IOException {
        var parameter = client.getParameter(GetParameterRequest.builder()
            .name(SSM_PARAMETER).withDecryption(true).build()).parameter();
        if (parameter == null || !SSM_PARAMETER.equals(parameter.name())
                || parameter.type() != ParameterType.SECURE_STRING
                || parameter.value() == null || parameter.value().isBlank()
                || parameter.value().length() > 8192) throw new IOException("Invalid FCM credential parameter");
        var info = json.readTree(parameter.value());
        if (!"service_account".equals(info.path("type").asText())
                || !project.equals(info.path("project_id").asText())
                || !"https://oauth2.googleapis.com/token".equals(info.path("token_uri").asText()))
            throw new IOException("Invalid FCM service account");
        try (var input = new ByteArrayInputStream(parameter.value().getBytes(StandardCharsets.UTF_8))) {
            return ServiceAccountCredentials.fromStream(input).createScoped(SCOPES);
        }
    }
    record Result(String code,boolean retry,boolean revoke){}
    Result send(String token,UUID id,String title,String body){
        if(!available())return new Result("NOT_CONFIGURED",true,false);
        try{
            if(credentials==null)credentials=loadCredentials();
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
