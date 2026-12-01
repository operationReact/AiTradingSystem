package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import in.aitradingsystem.backtest.PaperBacktestService;
import in.aitradingsystem.certification.IntradayStrategyEligibility;
import in.aitradingsystem.certification.IntradayStrategyEligibilityRepository;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.http.MediaType;

@Transactional
class TradingDeliveryProgressIT extends AbstractPostgresIT {
    @Autowired TradingDeliveryProgressService service;
    @Autowired JdbcClient jdbc;
    @Autowired MockMvc mvc;
    @Autowired CustomerIdentityStore identities;
    @Autowired TradingDeliveryObservationService observations;
    @Autowired in.aitradingsystem.marketdata.FnoVerifiedCompletedOhlcvOiStore fnoSource;
    @Autowired IntradayStrategyEligibilityRepository certificationEvidence;
    @Autowired TradingDeliverySourceReceiptService sourceReceipts;
    private static final String REV="a".repeat(40);
    private static final String REF="https://github.com/operationReact/AiTradingSystem/pull/2148";

    private TradingDeliveryProgressService.Ticket ticket(String id) {
        return service.snapshot().tickets().stream().filter(t->t.id().equals(id)).findFirst().orElseThrow();
    }
    private TradingDeliveryProgressService.Request request(long previous,String state,String kind,UUID key) {
        return new TradingDeliveryProgressService.Request(key,previous,1,state,kind,REF,REV,"TEST_ONLY");
    }
    private TradingDeliveryProgressService.Receipt review(String id,long previous) {
        return service.record(id,request(previous,"REVIEW","CI",UUID.randomUUID()));
    }
    private TradingDeliveryProgressService.Receipt accept(String id,long previous) {
        return service.record(id,request(previous,"VERIFIED","REVIEW",UUID.randomUUID()));
    }

    @Test void exactInventoryAndDependencyRegression() {
        var snapshot=service.snapshot();
        assertThat(snapshot.tickets()).hasSize(93);
        assertThat(snapshot.programs()).extracting(TradingDeliveryProgressService.Program::total)
            .containsExactly(50,12,12,10,9);
        assertThat(snapshot.tradingAuthority()).isFalse();
        assertThat(snapshot.programs()).allMatch(p->p.verified()==0);
        var first=review("P00-01",0);
        var accepted=accept("P00-01",first.sequence());
        assertThat(ticket("P00-01").status()).isEqualTo("VERIFIED");
        var second=review("P00-02",0);
        var accepted2=accept("P00-02",second.sequence());
        assertThat(ticket("P00-02").status()).isEqualTo("VERIFIED");
        var child=review("P00-03",0);
        accept("P00-03",child.sequence());
        assertThat(ticket("P00-03").status()).isEqualTo("VERIFIED");
        // Revoking a prerequisite invalidates all transitive dependents.
        service.record("P00-01",request(accepted.sequence(),"REOPENED","REVIEW",UUID.randomUUID()));
        assertThat(ticket("P00-02").status()).isEqualTo("BLOCKED");
        assertThat(ticket("P00-03").status()).isEqualTo("BLOCKED");
        assertThat(ticket("P00-02").receipt().sequence()).isEqualTo(accepted2.sequence());
    }

    @Test void completionCountsWithoutReviewAndDoesNotUnlockAcceptance() {
        var completion=service.record("P00-02",new TradingDeliveryProgressService.Request(
            UUID.randomUUID(),0,1,"IN_PROGRESS","CI",REF,REV,"IMPLEMENTATION_COMPLETED"));
        assertThat(ticket("P00-02").implementationCompleted()).isTrue();
        assertThat(ticket("P00-02").completionReceipt()).isEqualTo(completion);
        assertThat(ticket("P00-02").status()).isEqualTo("IN_PROGRESS");
        var program=service.snapshot().programs().getFirst();
        assertThat(program.completed()).isEqualTo(1);
        assertThat(program.verified()).isZero();
        var reviewed=review("P00-02",completion.sequence());
        assertThat(ticket("P00-02").implementationCompleted()).isTrue();
        assertThatThrownBy(()->accept("P00-02",reviewed.sequence()))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("Prerequisite acceptance required");
        service.record("P00-02",request(reviewed.sequence(),"REOPENED","REVIEW",UUID.randomUUID()));
        assertThat(ticket("P00-02").implementationCompleted()).isFalse();
        assertThat(service.snapshot().programs().getFirst().completed()).isZero();
        assertThat(service.snapshot().tradingAuthority()).isFalse();
    }

    @Test void completionRequiresExplicitEvidenceAndCannotOverwriteReview() {
        var activity=service.record("P00-01",request(0,"IN_PROGRESS","CI",UUID.randomUUID()));
        assertThat(ticket("P00-01").implementationCompleted()).isFalse();
        var completion=service.record("P00-01",new TradingDeliveryProgressService.Request(
            UUID.randomUUID(),activity.sequence(),1,"IN_PROGRESS","RUNTIME",REF,REV,"IMPLEMENTATION_COMPLETED"));
        var reviewed=review("P00-01",completion.sequence());
        assertThatThrownBy(()->service.record("P00-01",new TradingDeliveryProgressService.Request(
            UUID.randomUUID(),reviewed.sequence(),1,"IN_PROGRESS","CI",REF,REV,"IMPLEMENTATION_COMPLETED")))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("cannot overwrite review");
        accept("P00-01",reviewed.sequence());
        assertThat(ticket("P00-01").implementationCompleted()).isTrue();
        assertThat(service.snapshot().programs().getFirst().verified()).isEqualTo(1);
    }

    @Test void stageEvidenceRetainsLatestOfEachKindWithoutGrantingAcceptance() {
        var ci=service.record("SH-01",request(0,"IN_PROGRESS","CI",UUID.randomUUID()));
        var runtime=service.record("SH-01",request(ci.sequence(),"IN_PROGRESS","RUNTIME",UUID.randomUUID()));
        var data=service.record("SH-01",request(runtime.sequence(),"REVIEW","DATA",UUID.randomUUID()));
        var row=ticket("SH-01");
        assertThat(row.status()).isEqualTo("REVIEW");
        assertThat(row.receipt()).isEqualTo(data);
        assertThat(row.stageEvidence()).extracting(TradingDeliveryProgressService.StageEvidence::kind)
            .containsExactly("CI","DATA","RUNTIME");
        assertThat(service.snapshot().programs().stream().filter(p->p.program().equals("SHARED"))
            .findFirst().orElseThrow().verified()).isZero();
        var reopened=service.record("SH-01",request(data.sequence(),"REOPENED","REVIEW",UUID.randomUUID()));
        assertThat(ticket("SH-01").status()).isEqualTo("BACKLOG");
        assertThat(ticket("SH-01").receipt()).isEqualTo(reopened);
        assertThat(ticket("SH-01").stageEvidence()).hasSize(4);
    }

    @Test void prerequisiteReacceptedAfterReviewRequiresFreshReview() {
        var prerequisiteReview=review("SH-01",0);
        var prerequisiteAccepted=accept("SH-01",prerequisiteReview.sequence());
        var childReview=review("SH-02",0);

        var reopened=service.record("SH-01",request(prerequisiteAccepted.sequence(),
            "REOPENED","REVIEW",UUID.randomUUID()));
        var newReview=review("SH-01",reopened.sequence());
        accept("SH-01",newReview.sequence());

        assertThatThrownBy(() -> accept("SH-02",childReview.sequence()))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("fresh review required");
        assertThat(ticket("SH-02").receipt().sequence()).isEqualTo(childReview.sequence());
        assertThat(ticket("SH-02").status()).isEqualTo("REVIEW");

        var refreshed=review("SH-02",childReview.sequence());
        accept("SH-02",refreshed.sequence());
        assertThat(ticket("SH-02").status()).isEqualTo("VERIFIED");
    }

    @Test void idempotencyAndOwnerCheckpointIsolation() {
        var key=UUID.randomUUID();
        var input=request(0,"IN_PROGRESS","CI",key);
        var first=service.record("SH-01",input);
        assertThat(service.record("SH-01",input)).isEqualTo(first);
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_event WHERE receipt_key=:key")
            .param("key",key).query(Long.class).single()).isEqualTo(1L);
        String owner="delivery-it-owner-"+UUID.randomUUID();
        var customer=identities.provisionVerifiedIdentity("cognito","https://issuer.example/delivery-it",owner,"Delivery fixture",owner+"@example.test");
        jdbc.sql("""
            INSERT INTO owner_private_intraday_history_window
              (owner_subject,exchange,symbol_token,interval,date_from,date_through,attempted_at,status,expected_slots,present_slots)
            VALUES(:owner,'NSE','111','FIVE_MINUTE','2026-11-06','2026-11-06',now(),'SUCCEEDED',75,75)
            """).param("owner",owner).update();
        assertThat(observations.capture(owner)).isTrue();
        var observed=service.ownerSnapshot(owner,customer.id()).observations();
        assertThat(observed).filteredOn(o->o.metric().equals("HISTORY_WINDOWS_SUCCEEDED"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(1L);
        assertThat(service.ownerSnapshot(owner,UUID.randomUUID()).observations()).isEmpty();
        assertThat(service.ownerSnapshot(owner+"-other",customer.id()).observations()).isEmpty();
        assertThat(observed).anyMatch(o->o.program().equals("SWING") && o.metric().equals("NSE_DAILY_BACKFILL_ATTEMPTS_SUCCEEDED"));
        assertThat(observed).anyMatch(o->o.program().equals("FNO") && o.metric().equals("STORED_OHLCV_OI_SESSION_ROWS"));
        assertThat(observed).filteredOn(o->o.ticketId().equals("FO-02")
                && o.metric().equals("STR176_RIGHTS_JOINED_AS_OF_ROWS"))
            .singleElement().satisfies(o->{
                assertThat(o.state()).isEqualTo("OBSERVED");
                assertThat(o.source()).isEqualTo("FNO_V102_VERIFIED_SOURCE");
                assertThat(o.count()).isEqualTo(fnoSource.inspectHistoricalEligibility(o.observedAt()).rightsJoinedAsOfRows());
            });
        assertThat(observed).filteredOn(o->o.ticketId().equals("FO-02")
                && o.metric().equals("STR176_POSSIBLE_SEVEN_SESSION_WINDOWS"))
            .singleElement().satisfies(o->{
                assertThat(o.count()).isEqualTo(fnoSource.inspectHistoricalEligibility(o.observedAt()).possibleSevenSessionWindows());
            });
        assertThat(observed).filteredOn(o->o.ticketId().equals("FO-05")
                && o.metric().equals("INDEPENDENT_CERTIFICATION"))
            .singleElement().satisfies(o->{
                assertThat(o.state()).isEqualTo("NOT_CONNECTED");
                assertThat(o.count()).isNull();
            });
        assertThat(observed).anyMatch(o->o.program().equals("LONG_TERM") && o.metric().equals("MIND_PAPER_CYCLES"));
        assertThat(observed).filteredOn(o->o.metric().equals("REGISTERED_TICKET_DEFINITIONS"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(93L);
        assertThat(observed).filteredOn(o->o.metric().equals("TICKETS_WITH_RECEIPTS"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(1L);
        jdbc.sql("UPDATE trading_delivery_observation SET observed_at=now()-interval '20 minutes' WHERE owner_subject=:subject")
            .param("subject",owner).update();
        assertThat(service.ownerSnapshot(owner,customer.id()).observations())
            .allMatch(o->o.count()==null && "STALE".equals(o.state()));
    }

    @Test void eligibilityObservationReportsPersistedRegistryWithoutInventingIndependentCertification() {
        String subject="delivery-eligibility-"+UUID.randomUUID();
        var owner=identities.provisionVerifiedIdentity("cognito","https://issuer.example/delivery-it",
            subject,"Eligibility fixture",subject+"@example.test");
        long before=jdbc.sql("SELECT count(*) FROM intraday_strategy_eligibility WHERE intraday_in_scope")
            .query(Long.class).single();
        long reportedPolicyPending=jdbc.sql("SELECT count(*) FROM intraday_strategy_eligibility WHERE intraday_in_scope AND certification_status='POLICY_PENDING'")
            .query(Long.class).single();
        long jobsBefore=jdbc.sql("SELECT count(*) FROM intraday_certification_job").query(Long.class).single();
        long itemsBefore=jdbc.sql("SELECT count(*) FROM intraday_certification_job_item").query(Long.class).single();
        var certificationRows=certificationEvidence.findIntradayScope();
        long evidenceCandidates=certificationRows.stream().filter(row ->
            "COMPLETED".equals(row.evaluationStatus()) && "PASS".equals(row.backtestResult())
                && "PASS".equals(row.oosResult())).count();
        long validatedPairs=certificationRows.stream().filter(row ->
            "COMPLETED".equals(row.evaluationStatus()) && "PASS".equals(row.backtestResult())
                && "PASS".equals(row.oosResult())
                && certificationEvidence.hasMatchingPersistedCertificationEvidence(
                    row.strategyId(),row.certificationPolicyVersion(),row.evidenceRefs(),
                    PaperBacktestService.CERTIFICATION_MIN_SESSIONS)).count();
        jdbc.sql("""
            INSERT INTO intraday_strategy_eligibility(strategy_id,name,family,asset_class,trading_horizons,
                intraday_in_scope,intraday_classification,implementation_status,certification_status)
            VALUES(:id,'Delivery fixture','TEST','EQUITY','INTRADAY',true,'ELIGIBLE_PROPOSED','NOT_STARTED','POLICY_PENDING')
            """).param("id","delivery-fixture-"+UUID.randomUUID()).update();
        assertThat(observations.capture(subject)).isTrue();
        var metrics=service.ownerSnapshot(subject,owner.id()).observations();
        assertThat(metrics).filteredOn(o->o.ticketId().equals("P02-06")&&o.metric().equals("ELIGIBILITY_REGISTRY_ROWS"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(before+1);
        assertThat(metrics).filteredOn(o->o.ticketId().equals("P02-06")&&o.metric().equals("REGISTRY_REPORTED_POLICY_PENDING"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(reportedPolicyPending+1);
        var currentRows=certificationEvidence.findIntradayScope();
        for (String metric : java.util.List.of("EFFECTIVE_CERTIFIED","EFFECTIVE_EXPIRED",
                "EFFECTIVE_PAPER_READY","EFFECTIVE_LIVE_READY")) {
            assertThat(metrics).filteredOn(o->o.metric().equals(metric)).singleElement().satisfies(o->{
                assertThat(o.state()).isEqualTo("OBSERVED");
                long expected=currentRows.stream().filter(row->switch(metric) {
                    case "EFFECTIVE_CERTIFIED" -> "CERTIFIED".equals(row.effectiveCertificationStatus(o.observedAt()));
                    case "EFFECTIVE_EXPIRED" -> "EXPIRED".equals(row.effectiveCertificationStatus(o.observedAt()));
                    case "EFFECTIVE_PAPER_READY" -> row.executableForPaper(o.observedAt());
                    case "EFFECTIVE_LIVE_READY" -> row.executableForLive(o.observedAt());
                    default -> throw new IllegalArgumentException(metric);
                }).count();
                assertThat(o.count()).isEqualTo(expected);
            });
        }
        assertThat(metrics).filteredOn(o->o.ticketId().equals("P02-06")
                && o.metric().equals("INDEPENDENT_CERTIFICATION_EVIDENCE_ADAPTER"))
            .singleElement().satisfies(o->{
                assertThat(o.count()).isEqualTo(evidenceCandidates);
                assertThat(o.state()).isEqualTo("OBSERVED");
            });
        assertThat(metrics).filteredOn(o->o.ticketId().equals("P02-06")
                && o.metric().equals("CERTIFICATION_JOBS_OBSERVED"))
            .singleElement().extracting(TradingDeliveryProgressService.Observation::count)
            .isEqualTo(jobsBefore);
        assertThat(metrics).filteredOn(o->o.ticketId().equals("P02-06")
                && o.metric().equals("CERTIFICATION_ITEMS_OBSERVED"))
            .singleElement().extracting(TradingDeliveryProgressService.Observation::count)
            .isEqualTo(itemsBefore);
        assertThat(metrics).filteredOn(o->o.ticketId().equals("P02-06")
                && o.metric().equals("PERSISTED_RUN_PAIRS_VALIDATED"))
            .singleElement().extracting(TradingDeliveryProgressService.Observation::count)
            .isEqualTo(validatedPairs);
        assertThat(metrics).filteredOn(o->o.ticketId().equals("P02-06")
                && o.metric().equals("PERSISTED_RUN_PAIRS_REJECTED"))
            .singleElement().extracting(TradingDeliveryProgressService.Observation::count)
            .isEqualTo(evidenceCandidates-validatedPairs);
        assertThat(metrics).filteredOn(o->o.metric().equals("INDEPENDENT_CERTIFICATION"))
            .hasSize(3).allMatch(o->o.count()==null && "NOT_CONNECTED".equals(o.state()));
        assertThat(ticket("P02-06").status()).isEqualTo("BACKLOG");
        assertThat(service.snapshot().tradingAuthority()).isFalse();
    }

    @Test void availableGithubSourceDoesNotRollBackOwnerObservationRefresh() {
        String owner="delivery-github-"+UUID.randomUUID();
        var customer=identities.provisionVerifiedIdentity("cognito","https://issuer.example/delivery-it",
            owner,"Delivery fixture",owner+"@example.test");
        assertThat(observations.capture(owner)).isTrue();
        assertThat(service.ownerSnapshot(owner,customer.id()).observations())
            .filteredOn(o->o.metric().equals("GITHUB_SOURCE_CONNECTION"))
            .singleElement().satisfies(o->{
                assertThat(o.state()).isEqualTo("NOT_CONNECTED");
                assertThat(o.count()).isNull();
            });
        jdbc.sql("UPDATE trading_delivery_github_control SET status='AVAILABLE',last_checked_at=clock_timestamp() WHERE id=1").update();
        assertThat(observations.capture(owner)).isTrue();
        var refreshed=service.ownerSnapshot(owner,customer.id()).observations();
        assertThat(refreshed).filteredOn(o->o.metric().equals("GITHUB_SOURCE_CONNECTION"))
            .singleElement().satisfies(o->{
                assertThat(o.state()).isEqualTo("OBSERVED");
                assertThat(o.count()).isEqualTo(1L);
            });
        assertThat(refreshed).anyMatch(o->o.metric().equals("REGISTERED_TICKET_DEFINITIONS") && Long.valueOf(93L).equals(o.count()));

        // A new dashboard capture cannot renew a provider result that has aged out.
        jdbc.sql("UPDATE trading_delivery_github_control SET last_checked_at=clock_timestamp()-interval '16 minutes' WHERE id=1").update();
        assertThat(observations.capture(owner)).isTrue();
        assertThat(service.ownerSnapshot(owner,customer.id()).observations())
            .filteredOn(o->o.metric().equals("GITHUB_SOURCE_CONNECTION"))
            .singleElement().satisfies(o->{
                assertThat(o.state()).isEqualTo("STALE");
                assertThat(o.count()).isNull();
            });
        // A failed provider request is not equivalent to an unconfigured connection.
        jdbc.sql("UPDATE trading_delivery_github_control SET status='RATE_LIMITED',last_checked_at=clock_timestamp() WHERE id=1").update();
        assertThat(observations.capture(owner)).isTrue();
        assertThat(service.ownerSnapshot(owner,customer.id()).observations())
            .filteredOn(o->o.metric().equals("GITHUB_SOURCE_CONNECTION"))
            .singleElement().satisfies(o->{
                assertThat(o.state()).isEqualTo("UNAVAILABLE");
                assertThat(o.count()).isNull();
            });
        // A successful provider result restores the connection observation.
        jdbc.sql("UPDATE trading_delivery_github_control SET status='AVAILABLE',last_checked_at=clock_timestamp() WHERE id=1").update();
        assertThat(observations.capture(owner)).isTrue();
        assertThat(service.ownerSnapshot(owner,customer.id()).observations())
            .filteredOn(o->o.metric().equals("GITHUB_SOURCE_CONNECTION"))
            .singleElement().satisfies(o->{
                assertThat(o.state()).isEqualTo("OBSERVED");
                assertThat(o.count()).isEqualTo(1L);
            });
        assertThat(service.snapshot().tradingAuthority()).isFalse();
    }

    @Test void roomInventoryIncludesLegacyAndUnsupportedWithoutCrossOwnerLeakage() {
        String subject="room-inventory-"+UUID.randomUUID();
        String other=subject+"-other";
        var owner=identities.provisionVerifiedIdentity("cognito","https://issuer.example/delivery-it",subject,"Inventory owner",subject+"@example.test");
        var otherOwner=identities.provisionVerifiedIdentity("cognito","https://issuer.example/delivery-it",other,"Other owner",other+"@example.test");
        String[][] rows={{"EQUITY","INTRADAY","PAPER"},{"ALL","SWING","LIVE"},
            {"FNO","LONG_TERM","PAPER"},{"EQUITY","HELP_ME_CHOOSE","LIVE"}};
        for(int i=0;i<rows.length;i++) {
            jdbc.sql("""
                INSERT INTO customer_trading_room(id,user_id,name,focus,planned_budget_inr,risk_preference,mode,market_scope)
                VALUES(:id,:owner,:name,:focus,10000,'BALANCED',:mode,:scope)
                """).param("id",UUID.randomUUID()).param("owner",owner.id()).param("name","Inventory "+i)
                .param("focus",rows[i][1]).param("mode",rows[i][2]).param("scope",rows[i][0]).update();
        }
        jdbc.sql("""
            INSERT INTO customer_trading_room(id,user_id,name,focus,planned_budget_inr,risk_preference,mode,market_scope)
            VALUES(:id,:owner,'Other room','INTRADAY',10000,'BALANCED','PAPER','EQUITY')
            """).param("id",UUID.randomUUID()).param("owner",otherOwner.id()).update();
        assertThat(observations.capture(subject)).isTrue();
        var metrics=service.ownerSnapshot(subject,owner.id()).observations();
        assertThat(metrics).filteredOn(o->o.ticketId().equals("RM-01")&&o.metric().startsWith("ROOMS_")).hasSize(24);
        assertThat(metrics).filteredOn(o->o.metric().equals("TOTAL_OWNER_ROOMS"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(4L);
        assertThat(metrics).filteredOn(o->o.metric().equals("EXPLICIT_PRODUCT_ROOMS"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(1L);
        assertThat(metrics).filteredOn(o->o.metric().equals("LEGACY_OR_AMBIGUOUS_ROOMS"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(2L);
        assertThat(metrics).filteredOn(o->o.metric().equals("UNSUPPORTED_FNO_LONG_TERM_ROOMS"))
            .extracting(TradingDeliveryProgressService.Observation::count).containsExactly(1L);
        assertThat(service.ownerSnapshot(subject,otherOwner.id()).observations()).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM customer_trading_room WHERE user_id=:owner")
            .param("owner",owner.id()).query(Long.class).single()).isEqualTo(4L);
    }

    @Test void sourceReceiptRequiresPersistedRunAndCheckpointAndNeverOverridesReview() {
        UUID run=UUID.randomUUID();
        String token="delivery-"+run.toString().substring(0,8);
        jdbc.sql("""
            INSERT INTO candle_backfill_run(id,instrument_id,exchange,trading_symbol,symbol_token,
                interval,from_date,to_date,next_from_date,status,persisted_rows,completed_at)
            VALUES(:id,1,'NSE','DELIVERY-TEST',:token,'ONE_DAY','2026-11-06','2026-11-06',
                '2026-11-07','SUCCEEDED',1,now())
            """).param("id",run).param("token",token).update();
        assertThat(sourceReceipts.capture("not-a-revision")).isZero();
        sourceReceipts.capture(REV);
        assertThat(ticket("SW-01").receipt()).isNull();
        jdbc.sql("""
            INSERT INTO candle_backfill_checkpoint(run_id,chunk_from_date,chunk_to_date,status,persisted_rows)
            VALUES(:id,'2026-11-06','2026-11-06','SUCCEEDED',1)
            """).param("id",run).update();
        sourceReceipts.capture(REV);
        assertThat(ticket("SW-01").receipt()).isNull();
        jdbc.sql("""
            INSERT INTO market_candle(instrument_id,exchange,trading_symbol,symbol_token,interval,
                candle_time,open_price,high_price,low_price,close_price,volume)
            VALUES(1,'NSE','DELIVERY-TEST',:token,'ONE_DAY','2026-11-06T05:00:00Z',100,101,99,100,1)
            """).param("token",token).update();
        sourceReceipts.capture(REV);
        var first=ticket("SW-01").receipt();
        assertThat(first.state()).isEqualTo("IN_PROGRESS");
        assertThat(first.evidenceRef()).isEqualTo("RUN:"+run);
        assertThat(first.reasonCode()).isEqualTo("AUTO_SHARED_DAILY_BACKFILL_OBSERVED");
        assertThat(ticket("SH-04").status()).isEqualTo("IN_PROGRESS");
        assertThat(jdbc.sql("""
            SELECT count(*) FROM trading_delivery_source_provenance p
            JOIN candle_backfill_run r ON r.id=p.source_id
            WHERE p.receipt_sequence=:receipt AND p.source_recorded_at=r.completed_at
              AND p.source_recorded_at<=p.captured_at AND p.adapter_version='shared-source-v2'
            """).param("receipt",first.sequence()).query(Long.class).single()).isEqualTo(1L);
        assertThat(sourceReceipts.capture(REV)).isZero();
        var reviewed=review("SW-01",first.sequence());
        sourceReceipts.capture("b".repeat(40));
        assertThat(ticket("SW-01").receipt()).isEqualTo(reviewed);
        assertThat(service.snapshot().tradingAuthority()).isFalse();
    }

    @Test void certificationJobReceiptRequiresTerminalSharedJobAndPreservesReview() {
        UUID job=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO intraday_certification_job(id,idempotency_key,policy_version,dataset,interval,
                instrument_id,date_from,date_through,status,created_at,updated_at)
            VALUES(:id,:key,'fixture-policy','OWNER_PRIVATE_BROKER','FIVE_MINUTE',1,
                '2026-09-01','2026-11-30','COMPLETED',now()-interval '2 minutes',now()-interval '1 minute')
            """).param("id",job).param("key","delivery-"+job).update();
        jdbc.sql("""
            INSERT INTO intraday_certification_job_item(job_id,strategy_id,strategy_code,status,attempts,
                failure_code,updated_at)
            VALUES(:id,'DELIVERY-FIXTURE','VOLUME_BREAKOUT_V1','BLOCKED',1,
                'INSUFFICIENT_HISTORY',now()-interval '90 seconds')
            """).param("id",job).update();
        sourceReceipts.capture(REV);
        assertThat(ticket("P02-03").receipt()).isNull();
        jdbc.sql("UPDATE intraday_certification_job SET dataset='MARKET_CANDLE', status='RUNNING' WHERE id=:id")
            .param("id",job).update();
        sourceReceipts.capture(REV);
        assertThat(ticket("P02-03").receipt()).isNull();
        jdbc.sql("UPDATE intraday_certification_job SET status='COMPLETED' WHERE id=:id")
            .param("id",job).update();
        jdbc.sql("UPDATE intraday_certification_job_item SET status='RUNNING' WHERE job_id=:id")
            .param("id",job).update();
        sourceReceipts.capture(REV);
        assertThat(ticket("P02-03").receipt()).isNull();
        jdbc.sql("UPDATE intraday_certification_job_item SET status='BLOCKED' WHERE job_id=:id")
            .param("id",job).update();
        sourceReceipts.capture(REV);
        var receipt=ticket("P02-03").receipt();
        assertThat(receipt.state()).isEqualTo("IN_PROGRESS");
        assertThat(receipt.evidenceRef()).isEqualTo("RUN:"+job);
        assertThat(receipt.reasonCode()).isEqualTo("AUTO_SHARED_CERTIFICATION_JOB_OBSERVED");
        assertThat(ticket("P02-03").implementationCompleted()).isFalse();
        assertThat(ticket("P02-06").receipt()).isNull();
        assertThat(jdbc.sql("""
            SELECT count(*) FROM trading_delivery_source_provenance p
            JOIN intraday_certification_job j ON j.id=p.source_id
            WHERE p.receipt_sequence=:receipt AND p.source_recorded_at=j.updated_at
              AND p.adapter_version='shared-certification-job-v1'
            """).param("receipt",receipt.sequence()).query(Long.class).single()).isEqualTo(1L);
        assertThat(sourceReceipts.capture(REV)).isZero();
        var reviewed=review("P02-03",receipt.sequence());
        sourceReceipts.capture("b".repeat(40));
        assertThat(ticket("P02-03").receipt()).isEqualTo(reviewed);
        assertThat(service.snapshot().tradingAuthority()).isFalse();
    }

    @Test void standaloneCoverageCannotManufactureDatasetReceipt() {
        UUID provider=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO golden_data_provider(provider_id,provider_code,legal_name,source_kind)
            VALUES(:id,:code,'Isolated delivery test provider','EXTERNAL')
            """).param("id",provider).param("code","DELIVERY_"+provider.toString().replace("-","").toUpperCase()).update();
        jdbc.sql("""
            INSERT INTO golden_source_coverage_evidence(coverage_id,provider_id,source_domain,scope_id,
                dataset_digest,interval_name,from_date,through_date,expected_records,valid_records,
                first_available_at,last_available_at,quality_status,source_evidence_digest)
            VALUES(:id,:provider,'test_source',:scope,:digest,'FIVE_MINUTE','2026-11-06','2026-11-06',
                1,1,now()-interval '1 day',now()-interval '1 day','VERIFIED',:digest)
            """).param("id",UUID.randomUUID()).param("provider",provider)
            .param("scope",UUID.randomUUID().toString()).param("digest","d".repeat(64)).update();
        sourceReceipts.capture(REV);
        assertThat(ticket("P01-04").receipt()).isNull();
    }

    @Test void matchedCoverageCheckpointAndManifestCreateOnlyProgressWithOriginalClock() {
        UUID provider=UUID.randomUUID(),security=UUID.randomUUID(),listing=UUID.randomUUID();
        UUID job=UUID.randomUUID(),chunk=UUID.randomUUID(),coverage=UUID.randomUUID();
        String digest="e".repeat(64);
        jdbc.sql("""
            INSERT INTO golden_data_provider(provider_id,provider_code,legal_name,source_kind)
            VALUES(:id,:code,'Synthetic delivery custody fixture','EXTERNAL')
            """).param("id",provider).param("code","DELIVERY_"+provider.toString().replace("-","").toUpperCase()).update();
        jdbc.sql("""
            INSERT INTO golden_security_identity(security_id,issuer_name,identity_source,identity_evidence_digest)
            VALUES(:id,'Synthetic issuer','integration test',:digest)
            """).param("id",security).param("digest",digest).update();
        jdbc.sql("""
            INSERT INTO golden_listing_identity(listing_id,security_id,exchange,listing_series,listed_from,identity_evidence_digest)
            VALUES(:id,:security,'NSE','EQ','2020-01-01',:digest)
            """).param("id",listing).param("security",security).param("digest",digest).update();
        jdbc.sql("""
            INSERT INTO golden_dataset_backfill_job(job_id,provider_id,listing_id,source_domain,interval_name,
                from_date,through_date,dataset_revision,status)
            VALUES(:id,:provider,:listing,'daily_bars','ONE_DAY','2026-11-06','2026-11-06',1,'COMPLETE')
            """).param("id",job).param("provider",provider).param("listing",listing).update();
        jdbc.sql("""
            INSERT INTO golden_dataset_backfill_chunk(chunk_id,job_id,from_date,through_date,status,
                expected_records,valid_records,archive_uri,dataset_digest,source_evidence_digest)
            VALUES(:id,:job,'2026-11-06','2026-11-06','VERIFIED',1,1,'fixture://archive',:digest,:digest)
            """).param("id",chunk).param("job",job).param("digest",digest).update();
        jdbc.sql("""
            INSERT INTO golden_source_coverage_evidence(coverage_id,provider_id,source_domain,scope_id,
                dataset_digest,interval_name,from_date,through_date,expected_records,valid_records,
                first_available_at,last_available_at,quality_status,source_evidence_digest,recorded_at)
            VALUES(:id,:provider,'daily_bars',:scope,:digest,'ONE_DAY','2026-11-06','2026-11-06',
                1,1,now()-interval '2 days',now()-interval '2 days','VERIFIED',:digest,now()-interval '1 day')
            """).param("id",coverage).param("provider",provider).param("scope",listing.toString())
            .param("digest",digest).update();
        sourceReceipts.capture(REV);
        assertThat(ticket("P01-04").receipt()).isNull();
        jdbc.sql("""
            INSERT INTO golden_dataset_object_manifest(manifest_id,chunk_id,layer,manifest_digest,
                object_uri,object_version_id,object_sha256,object_size_bytes,schema_version,published_at,source_evidence_digest)
            VALUES(:id,:chunk,'BRONZE',:digest,'fixture://archive','fixture-version',:digest,10,'bars.v1',
                now()-interval '1 day',:digest)
            """).param("id",UUID.randomUUID()).param("chunk",chunk).param("digest",digest).update();
        sourceReceipts.capture(REV);
        var receipt=ticket("P01-04").receipt();
        assertThat(receipt.state()).isEqualTo("IN_PROGRESS");
        assertThat(receipt.evidenceRef()).isEqualTo("DATASET:"+digest);
        assertThat(jdbc.sql("""
            SELECT count(*) FROM trading_delivery_source_provenance p
            JOIN golden_source_coverage_evidence c ON c.coverage_id=p.source_id
            WHERE p.receipt_sequence=:receipt AND p.source_recorded_at=c.recorded_at
              AND p.source_recorded_at<p.captured_at
            """).param("receipt",receipt.sequence()).query(Long.class).single()).isEqualTo(1L);
        assertThat(sourceReceipts.capture(REV)).isZero();
        assertThat(service.snapshot().tradingAuthority()).isFalse();
    }

    @Test void rolledBackReceiptCannotBeReplayedAsCommittedEvidence() {
        UUID key=UUID.randomUUID();
        var first=service.record("SH-01",request(0,"IN_PROGRESS","CI",key));
        assertThat(ticket("SH-01").receipt()).isEqualTo(first);
        TestTransaction.flagForRollback();
        TestTransaction.end();
        TestTransaction.start();
        assertThat(ticket("SH-01").receipt()).isNull();
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_event WHERE receipt_key=:key")
            .param("key",key).query(Long.class).single()).isZero();
        var retry=service.record("SH-01",request(0,"IN_PROGRESS","CI",key));
        assertThat(service.record("SH-01",request(0,"IN_PROGRESS","CI",key))).isEqualTo(retry);
        assertThat(retry.sequence()).isNotEqualTo(first.sequence());
        assertThat(ticket("SH-01").status()).isEqualTo("IN_PROGRESS");
    }

    @Test void conflictingReceiptKeyCannotRewriteEvidence() {
        UUID key=UUID.randomUUID();
        service.record("SH-01",request(0,"IN_PROGRESS","CI",key));
        assertThatThrownBy(()->service.record("SH-01",request(0,"REVIEW","CI",key)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
            .hasMessageContaining("Receipt key already used");
    }

    @Test void unauthenticatedOperatorWriteCannotAppendEvidence() throws Exception {
        String key=UUID.randomUUID().toString();
        String body="""
            {"receiptKey":"%s","expectedSequence":0,"definitionVersion":1,"state":"IN_PROGRESS",
             "receiptKind":"CI","evidenceRef":"%s","revision":"%s","reasonCode":"TEST_ONLY"}
            """.formatted(key,REF,REV);
        mvc.perform(post("/api/operator/trading-delivery/tickets/SH-01/evidence")
            .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_event WHERE receipt_key=:key")
            .param("key",UUID.fromString(key)).query(Long.class).single()).isZero();
    }

    @Test void unauthorizedCustomerReadIsNotPublic() throws Exception {
        mvc.perform(get("/api/customer/mind/v1/delivery-progress"))
            .andExpect(status().isUnauthorized());
    }
}
