package in.aitradingsystem.marketdata;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class NseMarketCapIngestionServiceTest {
    private static final LocalDate DATE=LocalDate.of(2026,12,1);
    private static final String HEADER="Trade Date,Symbol,Series,Security Name,Category,Last Trade Date,Face Value(Rs.),Issue Size,Close Price/Paid up value(Rs.),Market Cap(Rs.)  \n";
    private static final String ROW="01 DEC 2026,20MICRONS,EQ,20 MICRONS LTD,Listed,01 DEC 2026,5.00,35286502,180.10,6355451875.20\n";
    @Test void parsesPublishedRupeeUnitsAndSeries() {
        var rows=NseMarketCapIngestionService.parse((HEADER+ROW).getBytes(StandardCharsets.UTF_8),DATE);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().tradingSymbol()).isEqualTo("20MICRONS-EQ");
        assertThat(rows.getFirst().cap()).isEqualByComparingTo("6355451875.20");
    }
    @Test void preservesNotTradedWithoutInventingDateAndExcludesAggregate() {
        var rows=NseMarketCapIngestionService.parse((HEADER+
            "01 DEC 2026,ELCIDIN,BE,ELCID INVESTMENTS LTD.,Permitted,Not Traded,10.00,200000,99995.00,19999000000.00\n"+
            "01 DEC 2026,Total,,,,,,,,19999000000.00\n").getBytes(StandardCharsets.UTF_8),DATE);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().lastTrade()).isNull();
        assertThat(rows.getFirst().tradingSymbol()).isEqualTo("ELCIDIN-BE");
    }
    @Test void rejectsDuplicateAndWrongSession() {
        assertThatThrownBy(()->NseMarketCapIngestionService.parse((HEADER+ROW+ROW).getBytes(StandardCharsets.UTF_8),DATE))
            .isInstanceOf(MarketDataException.class);
        assertThatThrownBy(()->NseMarketCapIngestionService.parse((HEADER+ROW).getBytes(StandardCharsets.UTF_8),DATE.minusDays(1)))
            .isInstanceOf(MarketDataException.class);
    }
}
