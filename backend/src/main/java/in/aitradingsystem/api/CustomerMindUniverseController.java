package in.aitradingsystem.api;

import in.aitradingsystem.scanner.ResearchScanRepository;
import in.aitradingsystem.scanner.MindRosterPolicy;
import java.util.UUID;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

@RestController
@RequestMapping("/api/customer/mind/v1")
public class CustomerMindUniverseController {
    private final ResearchScanRepository scans;
    public CustomerMindUniverseController(ResearchScanRepository scans) { this.scans=scans; }
    public record Universe(boolean enforced,int stockLimit,int nanoLimit,int selected,List<String> tradingSymbols,
        int otherLimit,int ceiling,int deepShortlistLimit,int priorityCount,int activeCount,int discoveryCount) {}
    @GetMapping("/universe")
    public ResponseEntity<Universe> universe() {
        var roster=scans.mindRoster();
        var plan=MindRosterPolicy.plan(roster,scans.mindStockLimit());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Universe(
            scans.mindUniverseEnforced(),scans.mindStockLimit(),scans.mindNanoLimit(),roster.size(),
            roster.stream().map(i->i.instrument().tradingSymbol()).toList(),
            scans.mindOtherLimit(),MindRosterPolicy.CEILING,scans.mindDeepLimit(),
            plan.priority().size(),plan.active().size(),plan.discovery().size()));
    }
    @GetMapping("/universe/shortlist")
    public ResponseEntity<List<ResearchScanRepository.MindShortlistEntry>> shortlist(@RequestParam UUID runId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(scans.mindShortlist(runId));
    }
}
