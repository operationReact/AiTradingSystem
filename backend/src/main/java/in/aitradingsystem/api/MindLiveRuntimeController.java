package in.aitradingsystem.api;

import in.aitradingsystem.scanner.MindLiveRuntime;
import in.aitradingsystem.scanner.MindLiveResearchEvaluator;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class MindLiveRuntimeController {
    private final MindLiveRuntime runtime;
    public MindLiveRuntimeController(MindLiveRuntime runtime){this.runtime=runtime;}
    public record Start(Map<String,Long> roster, Set<MindLiveResearchEvaluator.Rule> rules){}
    @GetMapping("/api/customer/mind/v1/live-processing")
    public ResponseEntity<MindLiveRuntime.Status> status(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.status());
    }
    @GetMapping("/api/customer/mind/v1/live-processing/stocks")
    public ResponseEntity<MindLiveRuntime.ActivitySnapshot> stocks(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.stockActivity());
    }
    @GetMapping("/api/customer/mind/v1/live-processing/stocks/{instrumentId}")
    public ResponseEntity<MindLiveRuntime.StockResearch> stockResearch(@PathVariable("instrumentId") long instrumentId){
        if(instrumentId<=0)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid instrument ID");
        try{return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.stockResearch(instrumentId));}
        catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Instrument not in active roster");}
    }
    @GetMapping("/api/admin/mind/live-processing/enrichment-priority")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<in.aitradingsystem.scanner.MindEnrichmentPriority.Snapshot> enrichmentPriority(
            @RequestParam(defaultValue="200") int limit){
        if(limit<1||limit>1500)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid enrichment limit");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.enrichmentPriority(limit));
    }
    @PostMapping("/api/admin/mind/live-processing/start")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<MindLiveRuntime.Status> start(@RequestBody Start request){
        if(request==null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try{return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.start(request.roster(),request.rules()));}
        catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid live research configuration");}
        catch(IllegalStateException ex){throw new ResponseStatusException(HttpStatus.CONFLICT,"Live research activation rejected");}
    }
    @GetMapping("/api/admin/mind/live-processing/source-preflight")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<MindLiveRuntime.SourcePreflight> sourcePreflight(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.sourcePreflight());
    }
    @GetMapping("/api/admin/mind/live-processing/current-preflight")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<MindLiveRuntime.CurrentPreflight> currentPreflight(){
        try{return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.currentPreflight());}
        catch(IllegalStateException ex){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Current roster evidence unavailable");}
    }
    public record StartCurrent(Set<MindLiveResearchEvaluator.Rule> rules,Integer target){
        public StartCurrent(Set<MindLiveResearchEvaluator.Rule> rules){this(rules,null);}
    }
    @PostMapping("/api/admin/mind/live-processing/start-current")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<MindLiveRuntime.Status> startCurrent(@RequestBody StartCurrent request){
        if(request==null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try{return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.startCurrent(request.rules(),request.target()));}
        catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid research configuration");}
        catch(IllegalStateException ex){throw new ResponseStatusException(HttpStatus.CONFLICT,"Current session activation rejected");}
    }
    @PostMapping("/api/admin/mind/live-processing/stop")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<MindLiveRuntime.Status> stop(){
        runtime.stop();return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.status());
    }
}
