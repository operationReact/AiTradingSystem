package in.aitradingsystem.marketdata;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharedIntradayImportControllerTest {
    private final Clock clock=Clock.fixed(Instant.parse("2026-12-12T12:00:00Z"),ZoneOffset.UTC);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final SharedIntradayWindowCoordinator coordinator=mock(SharedIntradayWindowCoordinator.class);
    private final LocalDate from=LocalDate.of(2026,8,1), through=LocalDate.of(2026,12,10);
    private final String key="NSE_EQ|INE002A01018";
    private final SharedIntradayImportController.Request request=
            new SharedIntradayImportController.Request(1,key,from,through);
    private final SharedIntradayImportController controller=
            new SharedIntradayImportController(coordinator,calendar,clock);

    private void eightySessions(){
        when(calendar.expectedSessionDates(from,through,HistoricalCandleInterval.FIVE_MINUTE))
                .thenReturn(IntStream.range(0,80).mapToObj(from::plusDays).toList());
    }

    @Test void explicitOptInAndExistingAdminAuthorizationRequired(){
        var condition=SharedIntradayImportController.class.getAnnotation(ConditionalOnProperty.class);
        assertArrayEquals(new String[]{"MINTTICK_SHARED_INTRADAY_IMPORT_ENABLED"},condition.name());
        assertEquals("true",condition.havingValue());
        assertFalse(condition.matchIfMissing());
        assertEquals("hasRole('ADMIN')",SharedIntradayImportController.class.getAnnotation(PreAuthorize.class).value());
    }

    @Test void returnsOnlyAggregateReceiptAndEnforcesCooldown(){
        eightySessions();
        when(coordinator.importWindow(1,key,from,through))
                .thenReturn(new SharedIntradayWindowCoordinator.Receipt(80,80,5900,100));
        var result=controller.importHistory(request);
        assertEquals(HttpStatus.OK,result.getStatusCode());
        assertEquals("no-store",result.getHeaders().getCacheControl());
        assertEquals(new SharedIntradayImportController.Receipt(80,80,5900,100),result.getBody());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS,
                assertThrows(ResponseStatusException.class,()->controller.importHistory(request)).getStatusCode());
        verify(coordinator,times(1)).importWindow(1,key,from,through);
    }

    @Test void rejectsInvalidOrIncompleteWindowBeforeInvokingSource(){
        when(calendar.expectedSessionDates(from,through,HistoricalCandleInterval.FIVE_MINUTE))
                .thenReturn(java.util.List.of());
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ResponseStatusException.class,()->controller.importHistory(request)).getStatusCode());
        var bad=new SharedIntradayImportController.Request(1,"BAD",from,through);
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ResponseStatusException.class,()->controller.importHistory(bad)).getStatusCode());
        verifyNoInteractions(coordinator);
    }

    @Test void underlyingGuardFailureDoesNotLeakProviderDetailsOrAllowImmediateRetry(){
        eightySessions();
        when(coordinator.importWindow(1,key,from,through))
                .thenThrow(new MarketDataException("SOURCE_RIGHTS","sensitive fixture"));
        var error=assertThrows(ResponseStatusException.class,()->controller.importHistory(request));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,error.getStatusCode());
        assertFalse(error.getMessage().contains("sensitive fixture"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS,
                assertThrows(ResponseStatusException.class,()->controller.importHistory(request)).getStatusCode());
        verify(coordinator,times(1)).importWindow(1,key,from,through);
    }
}
