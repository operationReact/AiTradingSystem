package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneNumericBatchTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TrendlyneRequestPlanner.Batch BATCH =
        new TrendlyneRequestPlanner.Batch(List.of("INFY","TCS"), List.of("roea","pe"));

    @Test void returnsOnlyRequestedNumericObservationsInRequestOrder() throws Exception {
        var input = JSON.readTree("""
            {"data":[{"stock_code":"TCS","roea":20,"pe":30,"other":1},
            {"nse_code":"INFY","roea":12.5,"pe":"25"},
            {"nse_code":"OTHER","roea":99}]}
            """);
        var values = TrendlyneNumericBatch.normalize(input,BATCH);
        assertEquals(List.of(
            new TrendlyneNumericBatch.Metric("INFY","roea",new BigDecimal("12.5")),
            new TrendlyneNumericBatch.Metric("TCS","roea",new BigDecimal("20")),
            new TrendlyneNumericBatch.Metric("TCS","pe",new BigDecimal("30"))), values);
    }

    @Test void rejectsDuplicateAndConflictingStockIdentities() throws Exception {
        var input = JSON.readTree("""
            [{"stock_code":"INFY","roea":12},{"nse_code":"INFY","roea":13},
             {"nse_code":"TCS","stock_code":"OTHER","roea":20}]
            """);
        assertTrue(TrendlyneNumericBatch.normalize(input,BATCH).isEmpty());
    }

    @Test void rejectsProviderErrorsAndUnknownLayouts() throws Exception {
        for (String source : List.of(
            "{\"error\":\"provider error\",\"data\":[{\"stock_code\":\"INFY\",\"roea\":12}]}",
            "{\"result\":[{\"stock_code\":\"INFY\",\"roea\":12}]}",
            "[{\"stock_code\":\"INFY\",\"roea\":null,\"pe\":true}]",
            "[{\"stock_code\":\"INFY\",\"status\":\"failed\",\"roea\":12}]",
            "\"| stock | roea | INFY | 12 |\"")) {
            assertTrue(TrendlyneNumericBatch.normalize(JSON.readTree(source),BATCH).isEmpty());
        }
    }

    @Test void rejectsUnrequestedAndOversizedBatches() throws Exception {
        assertTrue(TrendlyneNumericBatch.normalize(
            JSON.readTree("{\"stock_code\":\"OTHER\",\"roea\":12}"),BATCH).isEmpty());
        var oversized = new TrendlyneRequestPlanner.Batch(
            java.util.stream.IntStream.range(0,11).mapToObj(i->"S"+i).toList(),List.of("roea"));
        assertThrows(IllegalArgumentException.class,()->TrendlyneNumericBatch.normalize(null,oversized));
    }
}
