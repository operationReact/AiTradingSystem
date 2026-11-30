package in.aitradingsystem.api;

import in.aitradingsystem.paper.KillSwitchService;
import in.aitradingsystem.paper.PortfolioSquareOffService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operator kill switch and manual square-off for PAPER positions. The kill switch blocks new exposure
 * only. Square-off submits closing SELLs through the normal risk path. Every action is audited with its
 * actor, reason and request id.
 */
@RestController
@RequestMapping("/api/risk")
public class KillSwitchController {
    private final KillSwitchService killSwitch;
    private final PortfolioSquareOffService squareOff;

    public KillSwitchController(KillSwitchService killSwitch, PortfolioSquareOffService squareOff) {
        this.killSwitch = killSwitch;
        this.squareOff = squareOff;
    }

    public record KillSwitchRequest(@NotBlank @Size(max = 200) String reason,
                                    @NotBlank @Size(max = 200) String actor) {}

    public record SquareOffRequest(@NotBlank @Size(min = 8, max = 100) String requestId,
                                   @NotBlank @Size(max = 200) String actor) {}

    @GetMapping("/kill-switch")
    public KillSwitchService.Status status() {
        return killSwitch.status();
    }

    @PostMapping("/kill-switch/activate")
    public KillSwitchService.Activation activate(@Valid @RequestBody KillSwitchRequest request) {
        return killSwitch.activate(request.reason(), request.actor());
    }

    @PostMapping("/kill-switch/deactivate")
    public KillSwitchService.Status deactivate(@Valid @RequestBody KillSwitchRequest request) {
        return killSwitch.deactivate(request.reason(), request.actor());
    }

    @PostMapping("/square-off/portfolio")
    public PortfolioSquareOffService.Result squareOffPortfolio(@Valid @RequestBody SquareOffRequest request) {
        return squareOff.squareOffPortfolio(request.requestId(), request.actor());
    }

    @PostMapping("/square-off/positions/{symbol}")
    public PortfolioSquareOffService.Result squareOffPosition(@PathVariable String symbol,
            @Valid @RequestBody SquareOffRequest request) {
        return squareOff.squareOffPosition(symbol, request.requestId(), request.actor());
    }
}
