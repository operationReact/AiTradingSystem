package in.aitradingsystem.api;

import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.*;
import java.util.List;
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
            var batch=new Batch(status,null,null,null,0,0,0,List.of(),"fixture");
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
            assertSame(batch,response.getBody());
        }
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
