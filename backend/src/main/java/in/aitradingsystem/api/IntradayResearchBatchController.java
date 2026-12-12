package in.aitradingsystem.api;

import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Batch;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Request;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Status;
import in.aitradingsystem.instrument.InstrumentMasterException;
import java.util.concurrent.Semaphore;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** ADMIN-only, one instrument per batch; aggregate shared-market-data research, never order execution.
 * Existing admin security applies. No owner-private dataset, credentials, or raw candle export.
 */
@RestController
@RequestMapping("/api/admin/model-governance/intraday-research")
@PreAuthorize("hasRole('ADMIN')")
public class IntradayResearchBatchController {
    private final IntradayResearchBatchBacktestService batches;
    private final Semaphore singleBatch=new Semaphore(1);
    public IntradayResearchBatchController(IntradayResearchBatchBacktestService batches){
        this.batches=batches;
    }

    @PostMapping("/backtest")
    public ResponseEntity<Batch> run(@RequestBody Request request){
        if(!singleBatch.tryAcquire()){
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"An intraday research batch is already running");
        }
        try{
            var result=IntradayResearchBatchBacktestService.attachPreliminaryShortlist(batches.run(request));
            HttpStatus status=switch(result.status()){
                case COMPLETE_UNCERTIFIED -> HttpStatus.OK;
                case INVALID_REQUEST,INVALID_SPLIT -> HttpStatus.BAD_REQUEST;
                case INCOMPLETE_DATA,UNSUPPORTED_INSTRUMENT -> HttpStatus.UNPROCESSABLE_ENTITY;
                case EVALUATOR_ERROR -> HttpStatus.CONFLICT;
            };
            return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(result);
        }finally{
            singleBatch.release();
        }
    }
    @ExceptionHandler(InstrumentMasterException.class)
    ProblemDetail instrumentError(InstrumentMasterException ex){
        var status="INSTRUMENT_NOT_FOUND".equals(ex.code())?HttpStatus.NOT_FOUND:HttpStatus.UNPROCESSABLE_ENTITY;
        return ProblemDetail.forStatusAndDetail(status,"Instrument unavailable for research");
    }
}
