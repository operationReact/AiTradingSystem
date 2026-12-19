package in.aitradingsystem.notification.customer;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Isolated executor so push network latency cannot block Mind's scheduler. */
@Component
@ConditionalOnProperty(name="app.notifications.worker-enabled",havingValue="true",matchIfMissing=true)
public class CustomerNotificationWorker {
    private static final Logger log=LoggerFactory.getLogger(CustomerNotificationWorker.class);
    private final CustomerNotificationProjector projector;
    private final CustomerPushDispatcher dispatch;
    private final ScheduledExecutorService workers=Executors.newScheduledThreadPool(2,r->{var t=new Thread(r,"minttick-notifications");t.setDaemon(true);return t;});
    public CustomerNotificationWorker(CustomerNotificationProjector projector,CustomerPushDispatcher dispatch){this.projector=projector;this.dispatch=dispatch;}
    @PostConstruct void start(){
        workers.scheduleWithFixedDelay(()->safe(projector::project),30,15,TimeUnit.SECONDS);
        workers.scheduleWithFixedDelay(()->safe(dispatch::dispatch),35,5,TimeUnit.SECONDS);
    }
    private void safe(Runnable job){try{job.run();}catch(RuntimeException e){log.warn("Notification worker unavailable: {}",e.getClass().getSimpleName());}}
    @PreDestroy void close(){workers.shutdownNow();}
}
