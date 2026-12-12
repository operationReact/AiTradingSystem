package in.aitradingsystem.instrument;

import java.sql.Date;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * D20-02 historical research identity resolver; never an order routing service.
 *
 * A vendor token is not a durable security identifier. The alias must be
 * independently verified and recorded with its valid-time period and the time
 * its source information first became knowable. No guessing from today's
 * instrument_master, company names, ISINs or ticker similarity is allowed.
 *
 * Ambiguous aliases fail closed. The current broker feed and market_candle
 * primary key are deliberately untouched until a reviewed data migration.
 */
@Repository
public class GoldenListingIdentityRepository {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /**
     * Stricter news-research variant: broker token and the exact trading
     * symbol must both agree with the separately attested, source-dated alias.
     * Never infer issuer identity from a ticker similarity or today's master.
     * An ambiguous token throws, even when one alias happens to match symbol.
     */
    public Optional<UUID> resolveExactSymbolAsOf(
            String provider, String exchange, String providerToken,
            String tradingSymbol, Instant decisionAt) {
        if (tradingSymbol == null || tradingSymbol.isBlank()) {
            throw new IllegalArgumentException("tradingSymbol is required");
        }
        Optional<UUID> candidate = resolveAsOf(provider, exchange, providerToken, decisionAt);
        if (candidate.isEmpty()) return Optional.empty();
        var cutoff = OffsetDateTime.ofInstant(decisionAt, ZoneOffset.UTC);
        List<UUID> attested = jdbc.query("""
                SELECT DISTINCT a.listing_id
                  FROM golden_provider_symbol_alias a
                 WHERE a.listing_id = ?
                   AND a.provider = ?
                   AND a.exchange = ?
                   AND a.provider_token = ?
                   AND upper(a.trading_symbol) = upper(?)
                   AND a.valid_from <= ?
                   AND (a.valid_to IS NULL OR a.valid_to > ?)
                   AND a.first_available_at <= ?
                 LIMIT 1
                """, (rs, row) -> rs.getObject("listing_id", UUID.class),
                candidate.get(), provider, exchange, providerToken,
                tradingSymbol, cutoff, cutoff, cutoff);
        return attested.isEmpty() ? Optional.empty() : candidate;
    }

    /**
     * One read-only query for the exact 75 standard NSE cash slots.
     * Every slot must have exactly one listing per provider, with exact target
     * trading symbol evidence and the same listing throughout the session.
     * Ambiguous or missing evidence returns empty; no new rights are granted.
     */
    public Optional<UUID> resolveSharedFiveMinuteSession(
            String angelToken, String tradingSymbol, String upstoxKey, java.time.LocalDate session) {
        if (angelToken==null || angelToken.isBlank() || tradingSymbol==null
                || !tradingSymbol.endsWith("-EQ") || upstoxKey==null
                || !upstoxKey.matches("NSE_EQ\\|[A-Z0-9]{12}") || session==null)
            throw new IllegalArgumentException("Invalid shared session identity request");
        var open=OffsetDateTime.ofInstant(session.atTime(9,15).atZone(IST).toInstant(),ZoneOffset.UTC);
        record Match(int slot,String provider,UUID listing,boolean symbolMatches) {}
        List<Match> matches=jdbc.query("""
            SELECT s.slot, a.provider, a.listing_id,
                   bool_or(upper(a.trading_symbol)=upper(?)) AS symbol_matches
              FROM generate_series(0,74) AS s(slot)
              CROSS JOIN LATERAL (SELECT CAST(? AS timestamptz) + s.slot * interval '5 minutes' AS at) t
              JOIN golden_provider_symbol_alias a
                ON a.exchange='NSE'
               AND ((a.provider='ANGEL_ONE' AND a.provider_token=?)
                 OR (a.provider='UPSTOX' AND a.provider_token=?))
               AND a.valid_from<=t.at AND (a.valid_to IS NULL OR a.valid_to>t.at)
               AND a.first_available_at<=t.at
              JOIN golden_listing_identity l ON l.listing_id=a.listing_id
               AND l.exchange='NSE' AND l.listed_from<=?
               AND (l.delisted_on IS NULL OR l.delisted_on>?)
             GROUP BY s.slot,a.provider,a.listing_id
             ORDER BY s.slot,a.provider,a.listing_id
             LIMIT 151
            """,(rs,n)->new Match(rs.getInt("slot"),rs.getString("provider"),
                rs.getObject("listing_id",UUID.class),rs.getBoolean("symbol_matches")),
            tradingSymbol,open,angelToken,upstoxKey,Date.valueOf(session),Date.valueOf(session));
        if(matches.size()!=150)return Optional.empty();
        UUID listing=matches.getFirst().listing();
        for(int slot=0;slot<75;slot++){
            var angel=matches.get(slot*2);
            var upstox=matches.get(slot*2+1);
            if(angel.slot()!=slot || upstox.slot()!=slot || !"ANGEL_ONE".equals(angel.provider())
                    || !"UPSTOX".equals(upstox.provider()) || !angel.symbolMatches()
                    || !listing.equals(angel.listing()) || !listing.equals(upstox.listing()))
                return Optional.empty();
        }
        return Optional.of(listing);
    }

    private final JdbcTemplate jdbc;

    public GoldenListingIdentityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Resolve a provider token as it was valid AND first available at the
     * historical decision instant. A delisted security can still be resolved
     * for an earlier date, but never for dates outside its listing episode.
     *
     * @throws IllegalStateException when conflicting source evidence identifies
     *         more than one distinct listing for the same provider alias.
     */
    public Optional<UUID> resolveAsOf(
            String provider, String exchange, String providerToken, Instant decisionAt) {
        if (provider == null || provider.isBlank()
                || providerToken == null || providerToken.isBlank()
                || !("NSE".equals(exchange) || "BSE".equals(exchange))
                || decisionAt == null) {
            throw new IllegalArgumentException("provider, exchange, token and decision time required");
        }
        var timestamp = OffsetDateTime.ofInstant(decisionAt, ZoneOffset.UTC);
        var sessionDate = Date.valueOf(decisionAt.atZone(IST).toLocalDate());
        List<UUID> matches = jdbc.query("""
                SELECT DISTINCT a.listing_id
                  FROM golden_provider_symbol_alias a
                  JOIN golden_listing_identity l ON l.listing_id = a.listing_id
                 WHERE a.provider = ?
                   AND a.exchange = ?
                   AND l.exchange = a.exchange
                   AND a.provider_token = ?
                   AND a.valid_from <= ?
                   AND (a.valid_to IS NULL OR a.valid_to > ?)
                   AND a.first_available_at <= ?
                   AND l.listed_from <= ?
                   AND (l.delisted_on IS NULL OR l.delisted_on > ?)
                 ORDER BY a.listing_id
                 LIMIT 2
                """,
                (row, ignored) -> row.getObject("listing_id", UUID.class),
                provider, exchange, providerToken, timestamp, timestamp,
                timestamp, sessionDate, sessionDate);
        if (matches.size() > 1) {
            throw new IllegalStateException("ambiguous historical provider listing identity");
        }
        return matches.isEmpty() ? Optional.empty() : Optional.of(matches.get(0));
    }
}
