package in.aitradingsystem.tradingrooms;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionSettlementDownloaderTest {
    private static final LocalDate EXPIRY=LocalDate.of(2026,12,22);
    private static final String HEADER="DATE,INSTRUMENT,UNDERLYING,EXPIRY DATE,MTM SETTLEMENT PRICE\n";
    private static java.util.Optional<BigDecimal> parse(String rows){
        return MindOptionSettlementDownloader.parse(rows.getBytes(StandardCharsets.UTF_8),EXPIRY);
    }
    @Test void onlyExpiryDayNiftyIndexOptionValueIsSelected(){
        assertEquals(new BigDecimal("24501.50"),parse(HEADER+
            "22-DEC-2026,FUTIDX,NIFTY,22-DEC-2026,24500\n"+
            "22-DEC-2026,OPTIDX,BANKNIFTY,22-DEC-2026,51000\n"+
            "22-DEC-2026,OPTIDX,NIFTY,29-DEC-2026,24506\n"+
            "22-DEC-2026,OPTIDX,NIFTY,22-DEC-2026,24501.50\n").orElseThrow());
    }
    @Test void rejectsConflictWrongDateAndWrongSchema(){
        assertTrue(parse(HEADER+"22-DEC-2026,OPTIDX,NIFTY,22-DEC-2026,24500\n"+
            "22-DEC-2026,OPTIDX,NIFTY,22-DEC-2026,24501\n").isEmpty());
        assertTrue(parse(HEADER+"21-DEC-2026,OPTIDX,NIFTY,22-DEC-2026,24500\n").isEmpty());
        assertTrue(parse("DATE,PRICE\n22-DEC-2026,24500").isEmpty());
        assertTrue(parse(HEADER+"22-DEC-2026,OPTIDX,NIFTY,29-DEC-2026,24500\n").isEmpty());
    }
}
