package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.assertThat;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Isolated relational fixtures test custody checks, not actual market performance or certification. */
@Transactional
class PersistedCertificationFoldIntegrityIT extends AbstractPostgresIT {
    @Autowired IntradayStrategyEligibilityRepository repository;
    @Autowired JdbcTemplate jdbc;
    private static final LocalDate FROM = LocalDate.of(2025,1,1);
    private static final LocalDate TRAIN_TO = FROM.plusDays(59);
    private static final LocalDate VALID_FROM = TRAIN_TO.plusDays(1);
    private static final LocalDate TO = VALID_FROM.plusDays(59);
    private static final String POLICY = "test-fold-integrity";
    private record Fixture(String strategy, UUID full, UUID walk, UUID train, UUID validation) {
        List<String> refs() { return List.of("backtest:"+full,"walkforward:"+walk); }
    }

    @Test void matchedCompleteFoldIsAcceptedAsRelationalEvidenceOnly() {
        var f=fixture();
        assertThat(matches(f)).isTrue();
        assertThat(repository.find(f.strategy()).orElseThrow().certificationStatus()).isEqualTo("POLICY_PENDING");
    }

    @Test void nullDatasetOnEitherFoldFailsClosed() {
        var f=fixture();
        assertThat(matches(f)).isTrue();
        jdbc.update("UPDATE paper_backtest_run SET data_source=NULL WHERE id=?",f.train());
        assertThat(matches(f)).isFalse();
        jdbc.update("UPDATE paper_backtest_run SET data_source='MARKET_CANDLE' WHERE id=?",f.train());
        assertThat(matches(f)).isTrue();
        jdbc.update("UPDATE paper_backtest_run SET data_source=NULL WHERE id=?",f.validation());
        assertThat(matches(f)).isFalse();
    }

    @Test void missingPlannedFoldsFailClosed() {
        var f=fixture();
        assertThat(matches(f)).isTrue();
        // Expand the date range to require a second planned fold without adding it.
        LocalDate extended=TO.plusDays(120);
        jdbc.update("UPDATE paper_backtest_run SET to_date=? WHERE id=?",extended,f.full());
        jdbc.update("UPDATE backtest_walk_forward_run SET to_date=? WHERE id=?",extended,f.walk());
        jdbc.update("UPDATE intraday_certification_job SET date_through=? WHERE id=(SELECT job_id FROM intraday_certification_job_item WHERE strategy_id=?)",extended,f.strategy());
        assertThat(matches(f)).isFalse();
    }

    @Test void shiftedValidationWindowAndMismatchedSymbolFailClosed() {
        var f=fixture();
        assertThat(matches(f)).isTrue();
        jdbc.update("UPDATE paper_backtest_run SET trading_symbol='WRONG' WHERE id=?",f.validation());
        assertThat(matches(f)).isFalse();
        jdbc.update("UPDATE paper_backtest_run SET trading_symbol='TEST' WHERE id=?",f.validation());
        assertThat(matches(f)).isTrue();
        jdbc.update("UPDATE paper_backtest_run SET from_date=? WHERE id=?",VALID_FROM.minusDays(1),f.validation());
        jdbc.update("UPDATE backtest_walk_forward_fold SET validation_from=? WHERE walk_forward_id=?",VALID_FROM.minusDays(1),f.walk());
        assertThat(matches(f)).isFalse();
    }

    private boolean matches(Fixture f) {
        return repository.hasMatchingPersistedCertificationEvidence(f.strategy(),POLICY,f.refs(),60);
    }

    private Fixture fixture() {
        String strategy="test-fold-"+UUID.randomUUID();
        UUID full=backtest(FROM,TO), train=backtest(FROM,TRAIN_TO), validation=backtest(VALID_FROM,TO);
        UUID walk=UUID.randomUUID(), job=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO intraday_strategy_eligibility
              (strategy_id,name,family,asset_class,trading_horizons,intraday_in_scope,
               intraday_classification,implementation_status,evaluation_status,certification_status,
               certification_policy_version,backtest_result,oos_result)
            VALUES (?,'Fold fixture','TEST','EQUITY','INTRADAY',TRUE,'ELIGIBLE_PROPOSED',
                    'NOT_STARTED','COMPLETED','POLICY_PENDING',?,'PASS','PASS')
            """,strategy,POLICY);
        jdbc.update("""
            INSERT INTO backtest_walk_forward_run
              (id,instrument_id,exchange,trading_symbol,interval,strategy_code,strategy_version,
               from_date,to_date,training_window_days,validation_window_days,step_days,status,created_at,completed_at)
            VALUES (?,900001,'NSE','TEST','FIVE_MINUTE','TEST_FOLD_V1','v1',
                    ?,?,60,60,120,'SUCCEEDED',clock_timestamp()-interval '1 minute',clock_timestamp())
            """,walk,FROM,TO);
        jdbc.update("""
            INSERT INTO backtest_walk_forward_fold
              (walk_forward_id,fold_number,training_run_id,validation_run_id,
               training_from,training_to,validation_from,validation_to,
               training_return_percent,validation_return_percent,validation_max_drawdown_percent)
            VALUES (?,1,?,?,?,?,?,?,0,0,0)
            """,walk,train,validation,FROM,TRAIN_TO,VALID_FROM,TO);
        jdbc.update("""
            INSERT INTO intraday_certification_job
              (id,idempotency_key,policy_version,dataset,interval,instrument_id,date_from,date_through,status)
            VALUES (?,?,?,'MARKET_CANDLE','FIVE_MINUTE',900001,?,?,'COMPLETED')
            """,job,job.toString(),POLICY,FROM,TO);
        jdbc.update("""
            INSERT INTO intraday_certification_job_item
              (job_id,strategy_id,strategy_code,status,attempts,evaluation_status,backtest_result,
               oos_result,certification_status,eligible_sessions,backtest_run_id,walkforward_run_id)
            VALUES (?,?,'TEST_FOLD_V1','DONE',1,'COMPLETED','PASS','PASS','POLICY_PENDING',60,?,?)
            """,job,strategy,full,walk);
        return new Fixture(strategy,full,walk,train,validation);
    }

    private UUID backtest(LocalDate from,LocalDate to) {
        UUID id=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO paper_backtest_run
              (id,instrument_id,exchange,trading_symbol,symbol_token,interval,from_date,to_date,
               strategy_version,initial_capital,risk_per_trade_percent,fee_rate,slippage_rate,
               candles_evaluated,trade_count,winning_trades,losing_trades,win_rate_percent,
               gross_pnl,total_fees,net_pnl,final_equity,total_return_percent,max_drawdown_percent,
               strategy_code,data_source)
            VALUES (?,900001,'NSE','TEST','900001','FIVE_MINUTE',?,?,
                    'v1',100000,1,0.001,0.001,100,0,0,0,0,0,0,0,100000,0,0,
                    'TEST_FOLD_V1','MARKET_CANDLE')
            """,id,from,to);
        return id;
    }
}
