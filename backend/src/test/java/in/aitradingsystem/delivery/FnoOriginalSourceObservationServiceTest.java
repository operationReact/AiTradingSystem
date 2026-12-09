package in.aitradingsystem.delivery;

import in.aitradingsystem.marketdata.FnoVerifiedStrategy203206SourceStore;
import in.aitradingsystem.marketdata.FnoVerifiedStrategy207212SourceStore;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FnoOriginalSourceObservationServiceTest {
    private final Instant now=Instant.parse("2026-12-09T06:00:00Z");
    private final FnoVerifiedStrategy203206SourceStore first=mock(FnoVerifiedStrategy203206SourceStore.class);
    private final FnoVerifiedStrategy207212SourceStore second=mock(FnoVerifiedStrategy207212SourceStore.class);
    private final FnoOriginalSourceObservationService service=new FnoOriginalSourceObservationService(first,second);

    @Test void emptyReadersNeverProduceAttestation() {
        when(first.oneCurrent(anyString(),eq(now))).thenReturn(Optional.empty());
        when(second.oneCurrent(anyString(),eq(now))).thenReturn(Optional.empty());
        assertThat(service.inspect(now)).isEqualTo(new FnoOriginalSourceObservationService.Summary(10,0,10,0));
        for(int i=203;i<=206;i++) verify(first).oneCurrent("strategy.STR-"+i,now);
        for(int i=207;i<=212;i++) verify(second).oneCurrent("strategy.STR-"+i,now);
        verifyNoMoreInteractions(first,second);
    }

    @Test void countsOnlyExactNonFutureReaderProofsAndSeparatesFailure() {
        when(first.oneCurrent(anyString(),eq(now))).thenReturn(Optional.empty());
        when(second.oneCurrent(anyString(),eq(now))).thenReturn(Optional.empty());
        when(first.oneCurrent("strategy.STR-203",now)).thenReturn(Optional.of(
            new FnoVerifiedStrategy203206SourceStore.Proof("strategy.STR-203","UPSTOX_ANALYTICS","{}",now.minusSeconds(1),"a".repeat(64))));
        when(first.oneCurrent("strategy.STR-204",now)).thenReturn(Optional.of(
            new FnoVerifiedStrategy203206SourceStore.Proof("strategy.STR-203","UPSTOX_ANALYTICS","{}",now,"a".repeat(64))));
        when(second.oneCurrent("strategy.STR-207",now)).thenReturn(Optional.of(
            new FnoVerifiedStrategy207212SourceStore.Proof("strategy.STR-207","UPSTOX_ANALYTICS","{}",now.plusSeconds(1),"a".repeat(64))));
        when(second.oneCurrent("strategy.STR-208",now)).thenThrow(new IllegalStateException("private provider exception"));
        when(second.oneCurrent("strategy.STR-212",now)).thenReturn(Optional.of(
            new FnoVerifiedStrategy207212SourceStore.Proof("strategy.STR-212","ANGEL_ONE_SMARTAPI","{}",now,"b".repeat(64))));
        assertThat(service.inspect(now)).isEqualTo(new FnoOriginalSourceObservationService.Summary(10,2,7,1));
    }
}
