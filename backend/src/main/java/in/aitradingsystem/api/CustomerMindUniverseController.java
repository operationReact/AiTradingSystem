package in.aitradingsystem.api;

import in.aitradingsystem.scanner.ResearchScanRepository;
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
    public record Universe(boolean enforced,int stockLimit,int nanoLimit,int selected,List<String> tradingSymbols) {}
    @GetMapping("/universe")
    public ResponseEntity<Universe> universe() {
        var roster=scans.mindUniverse(scans.mindStockLimit());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Universe(
            scans.mindUniverseEnforced(),scans.mindStockLimit(),scans.mindNanoLimit(),roster.size(),
            roster.stream().map(i->i.tradingSymbol()).toList()));
    }
}
