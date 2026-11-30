package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class TradingDeliveryGithubSourceWorkerTest {
    private final ObjectMapper json=new ObjectMapper();
    private static final String SHA="a".repeat(40),REPO="operationReact/AiTradingSystem";
    private static final Instant NOW=Instant.parse("2026-11-30T13:00:00Z");
    private ObjectNode run() {
        var n=json.createObjectNode().put("id",123).put("html_url","https://github.com/"+REPO+"/actions/runs/123")
            .put("head_sha",SHA).put("head_branch","main").put("status","completed").put("conclusion","success")
            .put("path",".github/workflows/ec2-paper-ssm-app-deploy.yml").put("run_attempt",1)
            .put("updated_at",NOW.minusSeconds(1).toString());
        n.putObject("repository").put("full_name",REPO);return n;
    }
    @Test void completedExactRevisionAndCanonicalRepositoryAreRequired() {
        assertThat(TradingDeliveryGithubSourceWorker.validRun(run(),SHA,NOW)).isTrue();
        for(var entry:java.util.Map.of("head_sha","b".repeat(40),"head_branch","untrusted-fork",
                "status","in_progress","conclusion","failure","html_url","https://example.test/123",
                "updated_at",NOW.plusSeconds(1).toString(),"path","untrusted.yml").entrySet()) {
            assertThat(TradingDeliveryGithubSourceWorker.validRun(run().put(entry.getKey(),entry.getValue()),SHA,NOW)).isFalse();
        }
        var wrong=run();wrong.withObject("/repository").put("full_name","other/repository");
        assertThat(TradingDeliveryGithubSourceWorker.validRun(wrong,SHA,NOW)).isFalse();
    }
    @Test void mergedPullRequiresExactMergeCommitAndStableIdentity() {
        var n=json.createObjectNode().put("number",5).put("html_url","https://github.com/"+REPO+"/pull/5")
            .put("state","closed").put("merge_commit_sha",SHA).put("merged_at",NOW.minusSeconds(1).toString());
        n.putObject("base").put("ref","main").putObject("repo").put("full_name",REPO);
        assertThat(TradingDeliveryGithubSourceWorker.validPull(n,SHA,NOW)).isTrue();
        assertThat(TradingDeliveryGithubSourceWorker.validPull(n.deepCopy().putNull("merged_at"),SHA,NOW)).isFalse();
        assertThat(TradingDeliveryGithubSourceWorker.validPull(n.deepCopy().put("state","open"),SHA,NOW)).isFalse();
        assertThat(TradingDeliveryGithubSourceWorker.validPull(n,SHA.replace('a','b'),NOW)).isFalse();
    }
}
