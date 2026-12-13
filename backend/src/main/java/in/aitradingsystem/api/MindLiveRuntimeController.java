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
public final class MindLiveRuntimeController {
    private final MindLiveRuntime runtime;
    public MindLiveRuntimeController(MindLiveRuntime runtime){this.runtime=runtime;}
    public record Start(Map<String,Long> roster, Set<MindLiveResearchEvaluator.Rule> rules){}
    @GetMapping("/api/customer/mind/v1/live-processing")
    public ResponseEntity<MindLiveRuntime.Status> status(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.status());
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
    @PostMapping("/api/admin/mind/live-processing/stop")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<MindLiveRuntime.Status> stop(){
        runtime.stop();return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.status());
    }
}
