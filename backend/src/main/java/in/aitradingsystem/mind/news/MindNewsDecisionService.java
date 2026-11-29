package in.aitradingsystem.mind.news;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterException;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.news.feature.NewsContext;
import in.aitradingsystem.news.feature.NewsFeatureService;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Wires the persisted, rights-checked {@link NewsFeatureService} as-of context into the deterministic
 * {@link MindNewsDecisionEngine}. This is the server side of the News Analyzer &rarr; MintTick Mind
 * connection used in both PAPER and LIVE views.
 *
 * <p>The service resolves the trading symbol from the active instrument master, builds the as-of news
 * context (which independently enforces publisher rights and observation clocks), and returns Mind's
 * read-only conclusion. It performs no order action and no model call of its own.
 */
@Service
public class MindNewsDecisionService {
    private final NewsFeatureService newsFeatures;
    private final InstrumentMasterService instruments;
    /** PAPER-only posture: LIVE conclusions are advisory and off unless explicitly enabled by ops. */
    private final boolean liveConclusionsEnabled;

    public MindNewsDecisionService(NewsFeatureService newsFeatures, InstrumentMasterService instruments,
            @Value("${app.mind.news-decision.live-conclusions.enabled:false}") boolean liveConclusionsEnabled) {
        this.newsFeatures = newsFeatures;
        this.instruments = instruments;
        this.liveConclusionsEnabled = liveConclusionsEnabled;
    }

    /**
     * Mind's news conclusion for one instrument at one as-of instant.
     *
     * @param instrumentId    active broker instrument id
     * @param asOf            decision cutoff; evidence published or analyzed after it is never used
     * @param strategyDirection +1 long / -1 short when a strategy already selected the stock, else null
     *                          (news alone is asked to surface a candidate). Any non-zero value keeps
     *                          its sign; values outside {-1,+1} are normalized by sign.
     */
    public MindNewsDecision decide(long instrumentId, Instant asOf, Integer strategyDirection) {
        if (asOf == null) throw new IllegalArgumentException("asOf is required");
        Integer normalized = strategyDirection == null ? null
            : (strategyDirection == 0 ? null : Integer.signum(strategyDirection));

        Instrument instrument;
        try {
            instrument = instruments.requireActiveInstrument(instrumentId);
        } catch (InstrumentMasterException notFound) {
            // No invented symbol: an unknown instrument yields an explicit unavailable conclusion.
            NewsContext unavailable = NewsContext.unavailable(instrumentId, "UNKNOWN", asOf);
            return MindNewsDecisionEngine.decide(unavailable, normalized, false);
        }

        NewsContext context;
        try {
            context = newsFeatures.contextFor(instrumentId, instrument.tradingSymbol(), asOf);
        } catch (RuntimeException lookupFailed) {
            context = NewsContext.unavailable(instrumentId, instrument.tradingSymbol(), asOf);
        }
        return MindNewsDecisionEngine.decide(context, normalized, liveConclusionsEnabled);
    }
}
