package in.aitradingsystem.marketdata;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Dormant storage stage; no bean, endpoint, scheduler or activation.
 * A session is prepared only by the rights-gated reader. Existing rows are
 * never updated by this class. A conflicting row rolls back the entire session.
 * This does not protect against a separate legacy writer after commit, nor
 * substitute for durable source custody or rights-revocation enforcement.
 */
final class SharedUpstoxIntradaySessionStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SharedUpstoxIntradaySessionReader reader;

    SharedUpstoxIntradaySessionStore(JdbcTemplate jdbc, TransactionTemplate tx,
            SharedUpstoxIntradaySessionReader reader) {
        this.jdbc=Objects.requireNonNull(jdbc);
        this.tx=Objects.requireNonNull(tx);
        this.reader=Objects.requireNonNull(reader);
    }

    record Receipt(int inserted, int unchanged) {}

    Receipt importSession(long instrumentId,String upstoxKey,LocalDate session) {
        // Never hold database locks during the remote request.
        var rows=reader.prepare(instrumentId,upstoxKey,session);
        if(rows.size()!=75) throw rejected("INCOMPLETE_SESSION");
        // Avoid PostgreSQL NUMERIC(20,6) rounding or overflow.
        for(var row:rows) {
            for(var value:java.util.List.of(row.open(),row.high(),row.low(),row.close())) {
                try {
                    if(value.setScale(6,java.math.RoundingMode.UNNECESSARY).precision()>20)
                        throw rejected("UNREPRESENTABLE_PRICE");
                } catch(ArithmeticException ex) {
                    throw rejected("UNREPRESENTABLE_PRICE");
                }
            }
        }
        return Objects.requireNonNull(tx.execute(status->{
            reader.requireRights();
            int inserted=0;
            for(var row:rows) {
                var time=OffsetDateTime.ofInstant(row.candleTime(),ZoneOffset.UTC);
                int n=jdbc.update("""
                    INSERT INTO market_candle
                        (instrument_id,exchange,trading_symbol,symbol_token,catalogue_version,interval,
                         candle_time,open_price,high_price,low_price,close_price,volume,source,fetched_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT (exchange,symbol_token,interval,candle_time) DO NOTHING
                    """,row.instrumentId(),row.exchange(),row.tradingSymbol(),row.symbolToken(),
                    row.catalogueVersion(),row.interval(),time,row.open(),row.high(),row.low(),row.close(),
                    row.volume(),row.source(),OffsetDateTime.ofInstant(row.fetchedAt(),ZoneOffset.UTC));
                if(n==1) { inserted++; continue; }
                if(n!=0) throw rejected("UNEXPECTED_INSERT_COUNT");
                // Lock the existing row until commit, compare the exact identity,
                // source and economics. Do not replace its original fetched_at.
                var same=jdbc.query("""
                    SELECT instrument_id=? AND trading_symbol=?
                        AND catalogue_version IS NOT DISTINCT FROM ?
                        AND open_price=? AND high_price=? AND low_price=? AND close_price=?
                        AND volume=? AND (source=? OR source='UPSTOX_FINALIZED_MINUTE_AGGREGATE') AS matches
                      FROM market_candle
                     WHERE exchange=? AND symbol_token=? AND interval=? AND candle_time=?
                     FOR UPDATE
                    """,(rs,index)->rs.getBoolean("matches"),row.instrumentId(),
                    row.tradingSymbol(),row.catalogueVersion(),row.open(),row.high(),row.low(),row.close(),
                    row.volume(),row.source(),row.exchange(),row.symbolToken(),row.interval(),time);
                if(same.size()!=1 || !same.getFirst()) throw rejected("EXISTING_CANDLE_CONFLICT");
            }
            reader.requireRights();
            return new Receipt(inserted,rows.size()-inserted);
        }));
    }

    private static MarketDataException rejected(String reason) {
        return new MarketDataException("SHARED_INTRADAY_STORAGE_REJECTED",reason);
    }
}
