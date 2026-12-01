package in.aitradingsystem.marketdata;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Official NSE MCAP reference data only; no order, quote or AI calls. */
@Service
public class NseMarketCapIngestionService {
    private static final Logger log = LoggerFactory.getLogger(NseMarketCapIngestionService.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter DATE = new DateTimeFormatterBuilder()
        .parseCaseInsensitive().appendPattern("dd MMM uuuu").toFormatter(Locale.ENGLISH)
        .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter ZIP_DATE = DateTimeFormatter.ofPattern("ddMMyy");
    private static final DateTimeFormatter CSV_DATE = DateTimeFormatter.ofPattern("ddMMuuuu");
    private static final int MAX_ZIP = 10_000_000, MAX_CSV = 8_000_000;
    private static final List<String> HEADER = List.of("Trade Date","Symbol","Series","Security Name",
        "Category","Last Trade Date","Face Value(Rs.)","Issue Size","Close Price/Paid up value(Rs.)","Market Cap(Rs.)");
    record Security(String tradingSymbol,String series,String name,String category,LocalDate lastTrade,
        BigDecimal face,BigDecimal issue,BigDecimal close,BigDecimal cap) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final OfficialMarketSourceTransport transport;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final boolean enabled;

    public NseMarketCapIngestionService(JdbcTemplate jdbc, PlatformTransactionManager tx,
        OfficialMarketSourceTransport transport, MarketSessionCalendar calendar, Clock clock,
        @Value("${OFFICIAL_MARKET_CAP_REFRESH_ENABLED:false}") boolean enabled) {
        this.jdbc=jdbc; this.transaction=new TransactionTemplate(tx); this.transport=transport;
        this.calendar=calendar; this.clock=clock; this.enabled=enabled;
    }

    @Scheduled(initialDelayString="90000", fixedDelayString="21600000")
    public void refresh() {
        if (!enabled) return;
        try {
            var now=clock.instant().atZone(IST);
            LocalDate date=now.toLocalDate();
            if (now.toLocalTime().isBefore(LocalTime.of(18,0))) date=date.minusDays(1);
            for (int i=0;i<7;i++,date=date.minusDays(1)) {
                if (!calendar.isTradingDay(date)) continue;
                if (Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM nse_market_cap_report WHERE report_date=?)",Boolean.class,date))) return;
                try { ingest(date); return; }
                catch (MarketDataException ex) {
                    if (!"OFFICIAL_SOURCE_HTTP_404".equals(ex.code())) throw ex;
                }
            }
            log.warn("No recent completed-session NSE MCAP report available");
        } catch (RuntimeException ex) {
            log.warn("NSE MCAP refresh failed; prior report preserved: {}",ex.getMessage());
        }
    }

    private void ingest(LocalDate date) {
        URI uri=URI.create("https://nsearchives.nseindia.com/archives/equities/bhavcopy/pr/PR"
            +date.format(ZIP_DATE)+".zip");
        byte[] payload=extract(transport.get(uri,null,MAX_ZIP).payload(),date);
        List<Security> rows=parse(payload,date);
        if (rows.size()<1000 || rows.size()>10000) throw invalid("Unexpected security count");
        String sha;
        try { sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload)); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
        transaction.executeWithoutResult(status -> {
            int inserted=jdbc.update("""
                INSERT INTO nse_market_cap_report(report_date,observed_at,source_url,payload_sha256,csv_payload,row_count)
                VALUES (?,?,?,?,?,?) ON CONFLICT (report_date) DO NOTHING
                """,date,java.sql.Timestamp.from(clock.instant()),uri.toString(),sha,payload,rows.size());
            if (inserted==0) return;
            jdbc.batchUpdate("""
                INSERT INTO nse_market_cap_security(report_date,trading_symbol,series,security_name,category,last_trade_date,
                    face_value_inr,issue_size,close_price_inr,market_cap_inr)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """,rows,500,(ps,r)->{
                    ps.setObject(1,date);ps.setString(2,r.tradingSymbol());ps.setString(3,r.series());
                    ps.setString(4,r.name());ps.setString(5,r.category());ps.setObject(6,r.lastTrade());
                    ps.setBigDecimal(7,r.face());ps.setBigDecimal(8,r.issue());ps.setBigDecimal(9,r.close());ps.setBigDecimal(10,r.cap());
                });
            log.info("NSE MCAP imported date={} securityRows={} sha256={}",date,rows.size(),sha);
        });
    }

    static byte[] extract(byte[] zip,LocalDate date) {
        if (zip.length>MAX_ZIP) throw invalid("Oversize ZIP");
        String wanted="mcap"+date.format(CSV_DATE)+".csv";
        try (var in=new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (var entry=in.getNextEntry();entry!=null;entry=in.getNextEntry()) {
                // Bound inflation for every entry, not merely the selected entry.
                byte[] content=in.readNBytes(MAX_CSV+1);
                if (content.length>MAX_CSV) throw invalid("Oversize ZIP entry");
                if (!entry.isDirectory() && entry.getName().equalsIgnoreCase(wanted)) return content;
            }
        } catch(IOException ex) { throw invalid("Unreadable ZIP"); }
        throw invalid("MCAP entry missing");
    }

    static List<Security> parse(byte[] csv,LocalDate date) {
        String text=new String(csv,StandardCharsets.UTF_8).replaceFirst("^\\uFEFF","");
        String[] lines=text.split("\\R");
        if (lines.length<2 || !IndexConstituentCsv.splitCsv(lines[0]).stream().map(String::trim).toList().equals(HEADER))
            throw invalid("Unexpected MCAP header");
        List<Security> rows=new ArrayList<>();
        Set<String> identities=new HashSet<>();
        int summaries=0;
        for (int n=1;n<lines.length;n++) {
            if (lines[n].isBlank()) continue;
            var f=IndexConstituentCsv.splitCsv(lines[n]).stream().map(String::trim).toList();
            if (f.size()!=10) throw invalid("Malformed MCAP row");
            String symbol=f.get(1),series=f.get(2);
            if (series.isEmpty() && f.get(4).isEmpty()) {
                // Exchange aggregate rows are preserved in the raw report, not security rows.
                if (!Set.of("Listed","Permitted","Total").contains(symbol) || !LocalDate.parse(f.get(0),DATE).equals(date) || ++summaries>3) throw invalid("Unexpected summary row");
                continue;
            }
            if (!LocalDate.parse(f.get(0),DATE).equals(date) || !symbol.matches("[A-Z0-9&._-]{1,50}")
                || !series.matches("[A-Z0-9]{1,12}") || f.get(3).isEmpty() || f.get(3).length()>200
                || !Set.of("Listed","Permitted").contains(f.get(4))) throw invalid("Invalid MCAP security identity");
            String key=symbol+"-"+series;
            if (!identities.add(key)) throw invalid("Duplicate MCAP security identity");
            LocalDate last=f.get(5).isEmpty() || "Not Traded".equalsIgnoreCase(f.get(5)) ? null : LocalDate.parse(f.get(5),DATE);
            if (last!=null && last.isAfter(date)) throw invalid("Future last trade date");
            BigDecimal cap=new BigDecimal(f.get(9));
            if (cap.signum()<0) throw invalid("Negative market cap");
            rows.add(new Security(key,series,f.get(3),f.get(4),last,decimal(f.get(6)),decimal(f.get(7)),decimal(f.get(8)),cap));
        }
        return List.copyOf(rows);
    }
    private static BigDecimal decimal(String v) { return v.isEmpty()?null:new BigDecimal(v); }
    private static MarketDataException invalid(String message) { return new MarketDataException("INVALID_NSE_MCAP",message); }
}
