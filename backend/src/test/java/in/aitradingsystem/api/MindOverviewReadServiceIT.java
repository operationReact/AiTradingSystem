package in.aitradingsystem.api;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.support.AbstractPostgresIT;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@Transactional
class MindOverviewReadServiceIT extends AbstractPostgresIT {
    @Autowired JdbcTemplate jdbc;

    @Test
    void latestStatusSuppressesOlderCandidateAndMissingPlanCannotAuthorizeOrder() {
        Instant now=Instant.parse("2026-12-19T10:00:00Z");
        var reader=new MindOverviewReadService(jdbc,Clock.fixed(now,ZoneOffset.UTC),mock(GoldenSourceRightsRepository.class));
        String symbol="OVERVIEW-TEST-ONLY";
        var earlier=now.minusSeconds(120);
        var later=now.minusSeconds(60);
        add(symbol,"CANDIDATE_TEST",earlier,"RESEARCH_CANDIDATE");
        assertThat(reader.read().engines()).hasSize(8);
        assertThat(reader.recheck("FUTURES_POSITIONAL",symbol,"CANDIDATE_TEST",earlier).state()).isEqualTo("NO_PLAN");
        add(symbol,"CANDIDATE_TEST",later,"NO_TRADE");
        var snapshot=reader.read();
        assertThat(snapshot.readOnly()).isTrue();
        assertThat(snapshot.opportunities()).noneMatch(o->symbol.equals(o.symbol()));
        assertThat(snapshot.analystState()).isEqualTo("DISPLAY_UNVERIFIED");
        assertThat(snapshot.analysts()).isEmpty();
        assertThat(reader.recheck("FUTURES_POSITIONAL",symbol,"CANDIDATE_TEST",earlier).state()).isEqualTo("INVALIDATED");
    }

    @Test
    void recordedOptionPlanIsDisplayedButNeverAuthorizesOrderReview(){
        Instant now=Instant.parse("2026-12-18T08:00:00Z"),at=now.minusSeconds(60);
        var reader=new MindOverviewReadService(jdbc,Clock.fixed(now,ZoneOffset.UTC),mock(GoldenSourceRightsRepository.class));
        jdbc.update("""
            INSERT INTO mind_engine_observation(engine,cycle_at,evaluated_at,symbol,strategy,status,signal,reason,revision,option_plan)
            VALUES('OPTIONS_INTRADAY',?,?,'OPTION-PLAN-TEST','strategy.STR-196','RESEARCH_CANDIDATE','STRUCTURE_SETUP','TEST','test',CAST(? AS jsonb))
            """,Timestamp.from(at),Timestamp.from(at),"{\"legs\":[{\"strike\":25000}]}");
        var opportunity=reader.read().opportunities().stream().filter(o->"OPTION-PLAN-TEST".equals(o.symbol())).findFirst().orElseThrow();
        assertThat(opportunity.optionPlan().path("legs").size()).isEqualTo(1);
        assertThat(opportunity.plan()).isNull();
        assertThat(reader.recheck("OPTIONS_INTRADAY","OPTION-PLAN-TEST","strategy.STR-196",at).state())
            .isEqualTo("REVIEW_REQUIRED_RESEARCH_ONLY");
    }

    private void add(String symbol,String strategy,Instant at,String status) {
        jdbc.update("""
            INSERT INTO mind_engine_observation(engine,cycle_at,evaluated_at,symbol,strategy,status,signal,reason,revision)
            VALUES('FUTURES_POSITIONAL',?,?,?,?,?,?,?,?)
            """,Timestamp.from(at),Timestamp.from(at),symbol,strategy,status,
            "RESEARCH_CANDIDATE".equals(status)?"LONG":"NONE","TEST_REASON","test");
    }
}
