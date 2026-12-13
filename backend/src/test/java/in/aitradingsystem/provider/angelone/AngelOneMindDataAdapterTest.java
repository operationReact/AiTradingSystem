package in.aitradingsystem.provider.angelone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository.Use;
import in.aitradingsystem.marketdata.HistoricalCandleParser;
import in.aitradingsystem.marketdata.MarketDataException;
import in.aitradingsystem.marketdata.MarketSession;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.marketdata.MindEquityDataSource;
import in.aitradingsystem.scanner.MindLiveBarAggregator;
import in.aitradingsystem.scanner.MindLiveCurrentRoster;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AngelOneMindDataAdapterTest {
    private static final String KEY = "NSE_EQ|INE002A01018";
    private static final String TOKEN = "2885";
    private static final Instant OPEN = Instant.parse("2026-12-14T03:45:00Z");
    private static final Instant NEXT = OPEN.plusSeconds(60);
    private static final Instant NOW = NEXT.plusSeconds(65);
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final UUID VERSION = UUID.randomUUID();
    private static final Instrument INSTRUMENT = new Instrument(1, "NSE_CM", "NSE", TOKEN,
            "RELIANCE-EQ", "Reliance", "EQ", null, null, 1, BigDecimal.ONE, VERSION);
    private final AppAngelOneMarketFeedService app = mock(AppAngelOneMarketFeedService.class);
    private final MindLiveCurrentRoster catalogue = mock(MindLiveCurrentRoster.class);
    private final InstrumentMasterService instruments = mock(InstrumentMasterService.class);
    private final GoldenSourceRightsRepository rights = mock(GoldenSourceRightsRepository.class);
    private final MarketSessionCalendar calendar = mock(MarketSessionCalendar.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final ObjectMapper json = new ObjectMapper();
    private AngelOneMindDataAdapter adapter;

    @BeforeEach void setUp() {
        var date = OPEN.atZone(INDIA).toLocalDate();
        when(calendar.session(date)).thenReturn(new MarketSession(date, OPEN.atZone(INDIA),
                OPEN.plusSeconds(375 * 60).atZone(INDIA), true));
        when(app.available()).thenReturn(true);
        when(rights.isPermitted("ANGEL_ONE", "live_equity", Use.MODEL_INFERENCE, NOW)).thenReturn(true);
        when(instruments.requireActiveInstrument(1)).thenReturn(INSTRUMENT);
        when(catalogue.snapshot()).thenReturn(new MindLiveCurrentRoster.Snapshot(OPEN, NOW, "a".repeat(64), 100,
                Map.of(KEY, new MindLiveBarAggregator.Listing(1, "RELIANCE-EQ", TOKEN, VERSION))));
        adapter = new AngelOneMindDataAdapter(app, new HistoricalCandleParser(), catalogue, instruments,
                rights, calendar, clock, KEY);
    }

    @Test void coversOnlyApprovedAndVerifiedCashListings() {
        assertThat(adapter.currentRoster().eligible()).isEqualTo(100);
        assertThat(adapter.currentRoster().matched()).isOne();
        assertThat(adapter.verifyRoster(Map.of(KEY, 1L), NOW)).containsOnlyKeys(KEY);
        assertThatThrownBy(() -> adapter.verifyRoster(Map.of(KEY, 2L), NOW))
                .isInstanceOf(IllegalArgumentException.class);
        verify(catalogue).snapshot();
    }

    @Test void completedMinuteUsesBrokerOhlcvAndDiscardsDevelopingMinute() throws Exception {
        when(app.historicalCandles("NSE", TOKEN, "ONE_MINUTE", "2026-12-14 09:16", "2026-12-14 09:16"))
                .thenReturn(json.readTree("""
                        [["2026-12-14T09:16:00+05:30",100,103,99,102,47],
                         ["2026-12-14T09:17:00+05:30",102,102,102,102,1]]
                        """));
        assertThat(adapter.previousMinutes(List.of(KEY), NEXT)).singleElement().satisfies(candle -> {
            assertThat(candle.start()).isEqualTo(NEXT);
            assertThat(candle.volume()).isEqualTo(47);
            assertThat(candle.close()).isEqualByComparingTo("102");
        });
    }

    @Test void recoversOnlyACompleteChronologicalPrefix() throws Exception {
        when(app.historicalCandles("NSE", TOKEN, "ONE_MINUTE", "2026-12-14 09:15", "2026-12-14 09:16"))
                .thenReturn(json.readTree("""
                        [["2026-12-14T09:16:00+05:30",100,103,99,102,47]]
                        """))
                .thenReturn(json.readTree("""
                        [["2026-12-14T09:16:00+05:30",100,103,99,102,47],
                         ["2026-12-14T09:15:00+05:30",100,101,99,100,10]]
                        """));
        assertThat(adapter.recoverMinutes(KEY, NEXT, NOW)).isEmpty();
        assertThat(adapter.recoverMinutes(KEY, NEXT, NOW)).extracting(MindEquityDataSource.Minute::start)
                .containsExactly(OPEN, NEXT);
    }

    @Test void deniesUnauthorizedOrDevelopingCandleBeforeRequest() {
        assertThatThrownBy(() -> adapter.previousMinutes(List.of(KEY), NEXT.plusSeconds(60)))
                .isInstanceOf(IllegalArgumentException.class);
        when(rights.isPermitted("ANGEL_ONE", "live_equity", Use.MODEL_INFERENCE, NOW)).thenReturn(false);
        assertThatThrownBy(() -> adapter.previousMinutes(List.of(KEY), NEXT))
                .isInstanceOf(MarketDataException.class);
        verify(app, never()).historicalCandles(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test void mapsProviderRateLimitToGatewayContract() {
        when(app.historicalCandles(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new AngelOneException(AngelOneException.Kind.RATE_LIMITED, "RATE_LIMIT", "Limited"));
        assertThatThrownBy(() -> adapter.previousMinutes(List.of(KEY), NEXT))
                .isInstanceOf(MindEquityDataSource.RateLimited.class);
    }

    @Test void sharedStreamEmitsFreshLtpOnceWithoutInventingVolume() {
        List<MindEquityDataSource.Tick> ticks = new ArrayList<>();
        var stale = new CustomerAngelOneLiveQuoteService.LiveQuote(1, "NSE", "RELIANCE-EQ", BigDecimal.TEN,
                OPEN, OPEN.plusSeconds(1), "LIVE", "ANGEL_ONE_SMARTAPI_WS_V2");
        var fresh = new CustomerAngelOneLiveQuoteService.LiveQuote(1, "NSE", "RELIANCE-EQ", BigDecimal.TEN,
                NOW.minusSeconds(1), NOW, "LIVE", "ANGEL_ONE_SMARTAPI_WS_V2");
        when(app.snapshot(List.of(INSTRUMENT))).thenReturn(List.of(stale), List.of(fresh), List.of(fresh));
        try (var stream = (AngelOneMindLiveFeed) adapter.feed(Map.of(KEY, 1L), ticks::add)) {
            stream.sample();
            assertThat(stream.progress().fresh()).isZero();
            stream.sample();
            stream.sample();
            assertThat(ticks).singleElement().satisfies(tick -> {
                assertThat(tick.instrumentKey()).isEqualTo(KEY);
                assertThat(tick.cumulativeVolume()).isNull();
            });
            assertThat(stream.progress().fresh()).isOne();
        }
    }
}
