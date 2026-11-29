package in.aitradingsystem.mind.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterException;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.mind.news.MindNewsDecision.DataState;
import in.aitradingsystem.news.feature.NewsContext;
import in.aitradingsystem.news.feature.NewsFeaturePolicy;
import in.aitradingsystem.news.feature.NewsFeatureService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Wiring and fail-closed behaviour of the News Analyzer to MintTick Mind bridge. */
class MindNewsDecisionServiceTest {
    private static final Instant AS_OF = Instant.parse("2026-11-24T10:00:00Z");

    private static Instrument instrument() {
        return new Instrument(42L, "NSE_EQ", "NSE", "2885", "RELIANCE-EQ",
            "RELIANCE INDUSTRIES", "EQ", null, null, 1, null, null);
    }

    @Test
    void resolvesSymbolAndReturnsConclusion() {
        NewsFeatureService news = mock(NewsFeatureService.class);
        InstrumentMasterService instruments = mock(InstrumentMasterService.class);
        when(instruments.requireActiveInstrument(42L)).thenReturn(instrument());
        when(news.contextFor(anyLong(), anyString(), any())).thenReturn(
            new NewsContext(NewsFeaturePolicy.CONTRACT, 42L, "RELIANCE-EQ", AS_OF,
                NewsContext.STATUS_INCLUDED_EVIDENCE, new BigDecimal("0.6"), "POSITIVE", "LOW",
                1, 0, List.of(), NewsContext.LIMITATIONS, false, null, null));

        MindNewsDecisionService service = new MindNewsDecisionService(news, instruments, false);
        MindNewsDecision d = service.decide(42L, AS_OF, null);

        assertThat(d.tradingSymbol()).isEqualTo("RELIANCE-EQ");
        assertThat(d.direction()).isEqualTo("POSITIVE");
        assertThat(d.live().available()).isFalse();
        assertThat(d.paper().authorizesOrder()).isFalse();
    }

    @Test
    void unknownInstrument_failsClosedAsUnavailable() {
        NewsFeatureService news = mock(NewsFeatureService.class);
        InstrumentMasterService instruments = mock(InstrumentMasterService.class);
        when(instruments.requireActiveInstrument(anyLong()))
            .thenThrow(new InstrumentMasterException("INSTRUMENT_NOT_FOUND", "nope"));

        MindNewsDecisionService service = new MindNewsDecisionService(news, instruments, false);
        MindNewsDecision d = service.decide(999L, AS_OF, 1);

        assertThat(d.dataState()).isEqualTo(DataState.UNAVAILABLE);
        assertThat(d.confidencePercent()).isZero();
        assertThat(d.strategyAlignment()).isEqualTo("INSUFFICIENT_EVIDENCE");
    }

    @Test
    void newsLookupFailure_failsClosedAsUnavailable() {
        NewsFeatureService news = mock(NewsFeatureService.class);
        InstrumentMasterService instruments = mock(InstrumentMasterService.class);
        when(instruments.requireActiveInstrument(42L)).thenReturn(instrument());
        when(news.contextFor(anyLong(), anyString(), any())).thenThrow(new RuntimeException("db down"));

        MindNewsDecisionService service = new MindNewsDecisionService(news, instruments, false);
        MindNewsDecision d = service.decide(42L, AS_OF, null);

        assertThat(d.dataState()).isEqualTo(DataState.UNAVAILABLE);
        assertThat(d.tradingSymbol()).isEqualTo("RELIANCE-EQ");
    }
}
