package in.aitradingsystem.mind;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Explicitly disabled unless an operator selects one owner and one virtual room.
 * Exits are considered before new entries. Every fill is a separate atomic transaction.
 */
@Component
@ConditionalOnProperty(name="app.mind.live-paper.enabled",havingValue="true")
public class MindLivePaperBridgeScheduler {
    private static final Logger log=LoggerFactory.getLogger(MindLivePaperBridgeScheduler.class);
    private final MindLivePaperBridge bridge;
    public MindLivePaperBridgeScheduler(MindLivePaperBridge bridge){this.bridge=bridge;}

    @Scheduled(fixedDelayString="${app.mind.live-paper.poll-ms:5000}")
    public void poll(){
        if(!bridge.configured())return;
        boolean exitsHealthy=true;
        for(UUID signal:bridge.openTrades()){
            try{
                var result=bridge.exit(signal);
                if(result.orderId()!=null){
                    log.info("Mind PAPER exit signal={} order={} reason={}",signal,result.orderId(),result.state());
                    evidence(()->bridge.recordExitEvidence(signal));
                }
                else if(!"HOLD".equals(result.state())&&!"NO_OPEN_TRADE".equals(result.state())){
                    exitsHealthy=false;
                    log.warn("Mind PAPER protective exit unavailable signal={} reason={}",signal,result.state());
                }
            }catch(RuntimeException ex){
                exitsHealthy=false;
                log.warn("Mind PAPER exit transaction failed signal={} type={}",signal,ex.getClass().getSimpleName());
            }
        }
        // Recover expired cash even if entries are blocked by a protective exit.
        // Never treat a failed reconciliation as permission for new entries.
        try{
            int released=bridge.recoverExpiredReservations();
            if(released>0)log.info("Mind PAPER expired cash holds released count={}",released);
        }catch(RuntimeException ex){
            log.warn("Mind PAPER reservation recovery failed type={}",ex.getClass().getSimpleName());
            return;
        }
        if(!exitsHealthy)return;
        for(UUID signal:bridge.candidates()){
            try{
                var result=bridge.enter(signal);
                if(result.orderId()!=null){
                    log.info("Mind PAPER entry signal={} order={}",signal,result.orderId());
                    evidence(()->bridge.recordEntryEvidence(signal));
                }else evidence(()->bridge.recordDecision(signal,result.state()));
            }catch(RuntimeException ex){
                log.warn("Mind PAPER entry transaction failed signal={} type={}",signal,ex.getClass().getSimpleName());
                // Stop this pass on an unknown transaction outcome.
                return;
            }
        }
    }

    /** Trade-card evidence is separate from trading: a failure is logged and never stops a pass. */
    private static void evidence(Runnable write){
        try{write.run();}catch(RuntimeException ex){
            log.warn("Mind PAPER trade evidence not recorded type={}",ex.getClass().getSimpleName());
        }
    }
}
