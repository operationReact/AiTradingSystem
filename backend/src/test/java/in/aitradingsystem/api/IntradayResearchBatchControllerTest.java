package in.aitradingsystem.api;

import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.*;
import java.util.List;
import java.util.Optional;
import java.math.BigDecimal;
import java.time.LocalDate;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import in.aitradingsystem.backtest.IntradayResearchShortlist.HoldoutStatus;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IntradayResearchBatchControllerTest {
    @Test void endpointRequiresAdminMethodAuthorization(){
        assertEquals("hasRole('ADMIN')",IntradayResearchBatchController.class.getAnnotation(PreAuthorize.class).value());
    }

    @Test void mapsAllResearchOutcomesAndDisablesCaching(){
        var service=mock(IntradayResearchBatchBacktestService.class);
        var controller=new IntradayResearchBatchController(service);
        var request=mock(Request.class);
        for(var status:Status.values()){
            var batch=new Batch(status,null,null,null,80,60,20,List.of(),"fixture");
            when(service.run(request)).thenReturn(batch);
            var response=controller.run(request);
            var expected=switch(status){
                case COMPLETE_UNCERTIFIED -> HttpStatus.OK;
                case INVALID_REQUEST,INVALID_SPLIT -> HttpStatus.BAD_REQUEST;
                case INCOMPLETE_DATA,UNSUPPORTED_INSTRUMENT -> HttpStatus.UNPROCESSABLE_ENTITY;
                case EVALUATOR_ERROR -> HttpStatus.CONFLICT;
            };
            assertEquals(expected,response.getStatusCode());
            assertEquals("no-store",response.getHeaders().getCacheControl());
            if(status==Status.COMPLETE_UNCERTIFIED){
                assertNotNull(response.getBody().shortlist());
                assertTrue(response.getBody().shortlist().candidates().isEmpty());
                assertEquals("PRELIMINARY_UNCERTIFIED",response.getBody().shortlist().status());
            }else{
                assertSame(batch,response.getBody());
                assertNull(response.getBody().shortlist());
            }
        }
    }

    @Test void successfulBatchReturnsFrozenDevelopmentRankWithUncertifiedHoldoutDiagnostics(){
        var service=mock(IntradayResearchBatchBacktestService.class);
        var request=mock(Request.class);
        var controller=new IntradayResearchBatchController(service);
        var a=new Evaluation("A",Direction.LONG,metric(40,20),metric(15,-1),40,15);
        var b=new Evaluation("B",Direction.SHORT,metric(35,10),metric(15,100),35,15);
        var c=new Evaluation("C",Direction.LONG,metric(20,100),metric(20,100),20,20);
        var batch=new Batch(Status.COMPLETE_UNCERTIFIED,"FIXTURE-EQ",LocalDate.of(2025,1,1),
                LocalDate.of(2025,6,30),100,80,20,List.of(a,b,c),"fixture");
        when(service.run(request)).thenReturn(batch);
        var body=controller.run(request).getBody();
        assertEquals(batch.evaluations(),body.evaluations());
        assertEquals(batch.reason(),body.reason());
        assertEquals(Status.COMPLETE_UNCERTIFIED,body.status());
        var report=body.shortlist();
        assertEquals(10,report.limit());
        assertEquals(30,report.minimumDevelopmentTrades());
        assertEquals(10,report.minimumHoldoutTrades());
        assertEquals(List.of(a,b),report.candidates().stream().map(x->x.evaluation()).toList());
        assertEquals(HoldoutStatus.NON_POSITIVE_NET,report.candidates().get(0).holdoutStatus());
        assertEquals(HoldoutStatus.POSITIVE_NET_UNCERTIFIED,report.candidates().get(1).holdoutStatus());
        verify(service,times(1)).run(request);
    }

    private static Metrics metric(int trades,int net){
        var amount=BigDecimal.valueOf(net);
        return new Metrics(trades,0,0,trades,BigDecimal.ZERO,amount,BigDecimal.ZERO,amount,
                BigDecimal.ZERO,Optional.empty());
    }

    @Test void concurrentBatchIsRejectedAndPermitIsReleased() throws Exception {
        var service=mock(IntradayResearchBatchBacktestService.class);
        var controller=new IntradayResearchBatchController(service);
        var request=mock(Request.class);
        var entered=new CountDownLatch(1);
        var finish=new CountDownLatch(1);
        var batch=new Batch(Status.INVALID_REQUEST,null,null,null,0,0,0,List.of(),"fixture");
        when(service.run(request)).thenAnswer(invocation->{
            entered.countDown();
            if(!finish.await(5,TimeUnit.SECONDS))throw new IllegalStateException("test timeout");
            return batch;
        });
        try(var executor=Executors.newSingleThreadExecutor()){
            var running=executor.submit(()->controller.run(request));
            try{
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                var rejected=assertThrows(ResponseStatusException.class,()->controller.run(request));
                assertEquals(HttpStatus.TOO_MANY_REQUESTS,rejected.getStatusCode());
                verify(service,times(1)).run(request);
            }finally{finish.countDown();}
            assertEquals(HttpStatus.BAD_REQUEST,running.get(5,TimeUnit.SECONDS).getStatusCode());
        }
        assertEquals(HttpStatus.BAD_REQUEST,controller.run(request).getStatusCode());
    }

    @Test void serviceFailureDoesNotLeakConcurrencyPermit(){
        var service=mock(IntradayResearchBatchBacktestService.class);
        var controller=new IntradayResearchBatchController(service);
        var request=mock(Request.class);
        var batch=new Batch(Status.INCOMPLETE_DATA,null,null,null,0,0,0,List.of(),"fixture");
        when(service.run(request)).thenThrow(new IllegalStateException("fixture failure")).thenReturn(batch);
        assertThrows(IllegalStateException.class,()->controller.run(request));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,controller.run(request).getStatusCode());
    }
}
