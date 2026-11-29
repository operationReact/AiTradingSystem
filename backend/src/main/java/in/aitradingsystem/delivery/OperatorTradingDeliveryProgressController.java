package in.aitradingsystem.delivery;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Private operator evidence ingress. Never allow through the public account edge. */
@RestController
@PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
@RequestMapping("/api/operator/trading-delivery")
public class OperatorTradingDeliveryProgressController {
    private final TradingDeliveryProgressService service;
    public OperatorTradingDeliveryProgressController(TradingDeliveryProgressService service) {
        this.service=service;
    }
    @PostMapping("/tickets/{ticketId}/evidence")
    public ResponseEntity<TradingDeliveryProgressService.Receipt> record(
        @PathVariable String ticketId, @RequestBody TradingDeliveryProgressService.Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.record(ticketId,request));
    }
}
