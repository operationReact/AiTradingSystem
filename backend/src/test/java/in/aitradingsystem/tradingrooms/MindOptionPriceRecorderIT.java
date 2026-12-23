package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxFnoInstrumentUniverse.Contract;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService.DisplayQuote;
import in.aitradingsystem.support.AbstractPostgresIT;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Real PostgreSQL storage with a mocked feed; no provider calls. */
class MindOptionPriceRecorderIT extends AbstractPostgresIT {
    private static final Instant NOW=Instant.parse("2026-12-24T05:00:20Z");
    private static final String CALL="NSE_FO|REC1",STOCK="NSE_FO|REC2",CROSSED="NSE_FO|REC3";
    @Autowired JdbcTemplate jdbc;
    private final UpstoxFnoV3LiveFeedService stream=mock(UpstoxFnoV3LiveFeedService.class);
    private final FnoFuturesContractRegistry master=mock(FnoFuturesContractRegistry.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<UpstoxFnoV3LiveFeedService> feed=mock(ObjectProvider.class);

    @BeforeEach void setup(){
        jdbc.update("DELETE FROM mind_option_price_minute");jdbc.update("DELETE FROM mind_option_price_contract");
        when(feed.getIfAvailable()).thenReturn(stream);
        when(calendar.isInsideFnoSession(any())).thenReturn(true);
        listed(CALL,"NSE_INDEX|Nifty 50","CE");listed(STOCK,"NSE_EQ|INE002A01018","CE");listed(CROSSED,"NSE_INDEX|Nifty Bank","PE");
        when(stream.eligibleDisplaySnapshot()).thenReturn(List.of(quote(CALL,"101.05","101.35"),quote(STOCK,"10","11"),quote(CROSSED,"102","101")));
    }
    private void listed(String key,String underlying,String type){
        when(master.listedInstrument(key)).thenReturn(Optional.of(new Contract(key,underlying,"X","X",type,
            LocalDate.of(2026,12,29),new BigDecimal("25500"),65,new BigDecimal("5"),new BigDecimal("1800"),true)));
    }
    private DisplayQuote quote(String key,String bid,String ask){
        return new DisplayQuote(key,new BigDecimal("101.20"),null,5000L,new BigDecimal("12.5"),new BigDecimal("0.51"),
            null,null,null,new BigDecimal(bid),new BigDecimal(ask),NOW.minusSeconds(2),NOW.minusSeconds(1),900L,130L,195L,65L);
    }
    private MindOptionPriceRecorder recorder(boolean enabled,Instant now){
        return new MindOptionPriceRecorder(jdbc,feed,master,calendar,Clock.fixed(now,ZoneOffset.UTC),enabled);
    }
    private int count(){return jdbc.queryForObject("SELECT count(*) FROM mind_option_price_minute",Integer.class);}

    @Test void savesIndexOptionsOnceAMinuteAndIgnoresStocks(){
        var recorder=recorder(true,NOW);
        recorder.record();recorder.record();
        assertThat(count()).isEqualTo(2);
        var row=jdbc.queryForMap("""
            SELECT m.*,c.strike_paise,c.expiry FROM mind_option_price_minute m
            JOIN mind_option_price_contract c ON c.id=m.contract_id WHERE c.instrument_key=?
            """,CALL);
        assertThat(row).containsEntry("ltp_paise",10120).containsEntry("bid_paise",10105).containsEntry("ask_paise",10135)
            .containsEntry("bid_quantity",130).containsEntry("open_interest",5000L).containsEntry("strike_paise",2_550_000);
        assertThat(((java.sql.Timestamp)row.get("minute_at")).toInstant()).isEqualTo(Instant.parse("2026-12-24T05:00:00Z"));
    }
    @Test void crossedBookKeepsOnlyTheLastPrice(){
        recorder(true,NOW).record();
        var row=jdbc.queryForMap("""
            SELECT m.* FROM mind_option_price_minute m JOIN mind_option_price_contract c ON c.id=m.contract_id
            WHERE c.instrument_key=?
            """,CROSSED);
        assertThat(row).containsEntry("ltp_paise",10120).containsEntry("bid_paise",null).containsEntry("ask_quantity",null);
    }
    @Test void keepsTheLowestAndHighestTradablePriceBetweenSaves(){
        var recorder=recorder(true,NOW);
        when(stream.eligibleDisplaySnapshot()).thenReturn(List.of(quote(CALL,"80.00","80.50")),
            List.of(quote(CALL,"120.00","121.00")),List.of(quote(CALL,"101.05","101.35")));
        recorder.sample();recorder.sample();recorder.record();
        assertThat(jdbc.queryForMap("SELECT * FROM mind_option_price_minute"))
            .containsEntry("bid_paise",10105).containsEntry("bid_low_paise",8000).containsEntry("bid_high_paise",12000)
            .containsEntry("ask_low_paise",8050).containsEntry("ask_high_paise",12100);
    }
    @Test void aRestartReusesTheSameContract(){
        recorder(true,NOW).record();recorder(true,NOW.plusSeconds(60)).record();
        assertThat(count()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mind_option_price_contract",Integer.class)).isEqualTo(2);
    }
    @Test void savesNothingWhenOffOrMarketClosed(){
        recorder(false,NOW).record();
        when(calendar.isInsideFnoSession(any())).thenReturn(false);
        recorder(true,NOW).record();
        assertThat(count()).isZero();
    }
    @Test void dropsRowsOlderThanTheKeepPeriod(){
        recorder(true,NOW).record();
        recorder(true,NOW.plus(MindOptionPriceRecorder.KEEP).minusSeconds(60)).finishDay();
        assertThat(count()).isEqualTo(2);
        recorder(true,NOW.plus(MindOptionPriceRecorder.KEEP).plusSeconds(60)).finishDay();
        assertThat(count()).isZero();
    }
}
