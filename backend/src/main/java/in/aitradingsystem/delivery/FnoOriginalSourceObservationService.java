package in.aitradingsystem.delivery;

import in.aitradingsystem.marketdata.FnoVerifiedStrategy203206SourceStore;
import in.aitradingsystem.marketdata.FnoVerifiedStrategy207212SourceStore;
import java.time.Instant;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * Aggregate only the ten independently read original-source envelopes.
 * Readers validate canonical payload digest, rights, expiry and uniqueness.
 * No raw payload, account identity, provider credential, or private source ID
 * is returned or retained. An envelope is not an economic evaluation.
 */
@Service
public final class FnoOriginalSourceObservationService {
    private final FnoVerifiedStrategy203206SourceStore first;
    private final FnoVerifiedStrategy207212SourceStore second;

    public FnoOriginalSourceObservationService(FnoVerifiedStrategy203206SourceStore first,
            FnoVerifiedStrategy207212SourceStore second) {
        this.first=Objects.requireNonNull(first);
        this.second=Objects.requireNonNull(second);
    }

    public record Summary(int audited, int attested, int missing, int unavailable) {}

    public Summary inspect(Instant asOf) {
        Objects.requireNonNull(asOf);
        int attested=0, missing=0, unavailable=0;
        for (int strategy=203;strategy<=212;strategy++) {
            String id="strategy.STR-"+strategy;
            try {
                boolean valid;
                if (strategy<=206) {
                    var result=first.oneCurrent(id,asOf);
                    valid=result!=null && result.filter(p->matches(id,p.strategyId(),
                        p.originalFirstKnownAt(),asOf)).isPresent();
                } else {
                    var result=second.oneCurrent(id,asOf);
                    valid=result!=null && result.filter(p->matches(id,p.strategyId(),
                        p.originalFirstKnownAt(),asOf)).isPresent();
                }
                if (valid) attested++; else missing++;
            } catch (RuntimeException unavailableSource) {
                // Query failure must never be represented as a missing source
                // or a positive attestation. Do not emit provider exceptions.
                unavailable++;
            }
        }
        return new Summary(10,attested,missing,unavailable);
    }

    private static boolean matches(String expected, String actual, Instant knownAt, Instant asOf) {
        return expected.equals(actual) && knownAt!=null && !knownAt.isAfter(asOf);
    }
}
