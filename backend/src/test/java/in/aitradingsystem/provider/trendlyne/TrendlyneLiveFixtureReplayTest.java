package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static in.aitradingsystem.provider.trendlyne.TrendlyneCategoryResearchService.Category.*;
import static org.junit.jupiter.api.Assertions.*;

/** Operator-owned replay of the captured real provider responses; no network,
 * credentials, calls or quota reservations. Fixture data is not committed.
 * MINTTICK_TRENDLYNE_REPLAY_FIXTURE points to the decoded captured JSON file. */
@EnabledIfEnvironmentVariable(named="MINTTICK_TRENDLYNE_REPLAY_FIXTURE",matches=".+")
class TrendlyneLiveFixtureReplayTest {
    @Test void replayCapturedSingleBatchAndCategoryResults() throws Exception {
        Path file=Path.of(System.getenv("MINTTICK_TRENDLYNE_REPLAY_FIXTURE"));
        assertTrue(Files.isRegularFile(file) && Files.size(file)<=2_000_000,"Invalid replay fixture");
        var fixture=new ObjectMapper().readTree(file.toFile());
        for(var e:Map.of("single",3,"batch",9,"expanded_batch",27).entrySet()) {
            var item=fixture.path(e.getKey());
            var batch=new TrendlyneRequestPlanner.Batch(strings(item.path("arguments").path("stock_codes")),
                strings(item.path("arguments").path("parameters")));
            var values=TrendlyneNumericBatch.normalize(
                TrendlyneAcceptanceEvidence.payload(item.path("response").path("result")),batch);
            assertEquals(e.getValue().intValue(),values.size(),e.getKey()+" observation count");
        }
        var categories=Map.ofEntries(Map.entry("entities",ENTITY_SEARCH),Map.entry("overview",OVERVIEW),
            Map.entry("technical",TECHNICAL),Map.entry("news",NEWS),Map.entry("events",EVENTS),
            Map.entry("shareholding",SHAREHOLDING),Map.entry("sast",INSIDER),Map.entry("bulblockdeal",BULK_BLOCK),
            Map.entry("documents",DOCUMENTS),Map.entry("semantic_batch",SEMANTIC_STOCKS),
            Map.entry("underlying",INDEX_UNDERLYING));
        for(var e:categories.entrySet()) {
            var item=fixture.path(e.getKey());
            var arguments=item.path("arguments");
            String subject=arguments.path("stock_code").asText(arguments.path("StockCode")
                .asText(arguments.path("query").asText("")));
            var evidence=TrendlyneCategoryEvidence.extract(e.getValue(),subject,
                TrendlyneAcceptanceEvidence.categoryPayload(item.path("response").path("result")));
            assertTrue(!evidence.sections().isEmpty() || !evidence.tables().isEmpty(),e.getKey());
            if(e.getValue()==INSIDER || e.getValue()==BULK_BLOCK) assertTrue(evidence.partial(),e.getKey());
        }
        assertThrows(TrendlyneAcceptanceEvidence.PlanRestricted.class,()->
            TrendlyneAcceptanceEvidence.categoryPayload(fixture.path("ohlc_weekly").path("response").path("result")));
        System.out.println("TRENDLYNE_CAPTURED_PROVIDER_REPLAY: VERIFIED; numeric=39; category_fixtures=11; plan_restricted=1");
    }

    private static List<String> strings(JsonNode values) {
        assertTrue(values.isArray());
        var list=new java.util.ArrayList<String>();
        values.forEach(v->list.add(v.asText()));
        return List.copyOf(list);
    }
}
