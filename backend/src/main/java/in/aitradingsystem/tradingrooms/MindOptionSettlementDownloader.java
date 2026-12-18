package in.aitradingsystem.tradingrooms;

import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.time.format.*;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Bounded, opt-in public clearing report fetch for actual open NIFTY PAPER legs only. */
@Service
@ConditionalOnProperty(name="app.mind.fno-settlement-download.enabled",havingValue="true")
class MindOptionSettlementDownloader {
    private static final Logger LOG=LoggerFactory.getLogger(MindOptionSettlementDownloader.class);
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final int MAX_BYTES=2*1024*1024;
    private static final String HOST="https://nsearchives.nseindia.com/archives/nsccl/fao/";
    private static final List<String> HEADER=List.of("DATE","INSTRUMENT","UNDERLYING","EXPIRY DATE","MTM SETTLEMENT PRICE");
    private final JdbcClient jdbc;
    private final Clock clock;
    MindOptionSettlementDownloader(JdbcClient jdbc,Clock clock){this.jdbc=jdbc;this.clock=clock;}

    @Scheduled(fixedDelay=600000,initialDelay=60000)
    public void fetchPending(){
        var now=clock.instant().atZone(IST);
        LocalDate through=now.toLocalTime().isBefore(LocalTime.of(17,0))?now.toLocalDate().minusDays(1):now.toLocalDate();
        record Pending(String underlying,String symbol,LocalDate expiry){}
        // Cash-settled (index) baskets only; physically settled stock options never use this report.
        var pending=jdbc.sql("""
            SELECT DISTINCT b.underlying_key,b.underlying_symbol,l.expiry FROM mind_option_paper_basket_leg l
            JOIN mind_option_paper_basket b ON b.id=l.basket_id
            LEFT JOIN mind_option_nifty_settlement s ON s.underlying_key=b.underlying_key AND s.expiry=l.expiry
            WHERE b.closed_at IS NULL AND b.settlement_kind='CASH' AND b.underlying_key LIKE 'NSE\\_INDEX|%' AND s.expiry IS NULL AND l.expiry<=:through
            ORDER BY l.expiry,b.underlying_key LIMIT 6
            """).param("through",through).query((rs,i)->new Pending(rs.getString(1),rs.getString(2),rs.getObject(3,LocalDate.class))).list();
        for(var item:pending){
            var expiry=item.expiry();
            try {
                String file="FOSett_prce_"+expiry.format(DateTimeFormatter.ofPattern("ddMMyyyy"))+".csv";
                byte[] bytes=download(file);
                var spot=parse(bytes,expiry,item.symbol());
                if(spot.isEmpty())continue;
                String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                jdbc.sql("""
                    INSERT INTO mind_option_nifty_settlement(underlying_key,underlying_symbol,expiry,underlying_price,source_file,source_sha256,attested_by,source_kind,recorded_at)
                    VALUES(:underlying,:symbol,:expiry,:price,:file,:sha,'NSE_ARCHIVE_DOWNLOADER','NSE_ARCHIVE_HTTPS',:at)
                    ON CONFLICT(underlying_key,expiry) DO NOTHING
                    """).param("underlying",item.underlying()).param("symbol",item.symbol()).param("expiry",expiry).param("price",spot.get()).param("file",file).param("sha",digest)
                    .param("at",java.sql.Timestamp.from(clock.instant())).update();
            }catch(Exception unavailable){
                // Retry on next bounded poll; do not log report content or substitute a closing candle.
                LOG.warn("{} settlement archive unavailable for {}: {}",item.symbol(),expiry,unavailable.getClass().getSimpleName());
            }
        }
    }
    private static byte[] download(String file) throws Exception {
        var connection=(HttpsURLConnection)URI.create(HOST+file).toURL().openConnection();
        connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(5000);connection.setReadTimeout(8000);
        connection.setRequestProperty("Accept","text/csv,application/octet-stream");
        try{
            if(connection.getResponseCode()!=200)throw new java.io.IOException("SETTLEMENT_HTTP_STATUS");
            if(connection.getContentLengthLong()>MAX_BYTES)throw new java.io.IOException("SETTLEMENT_TOO_LARGE");
            try(InputStream in=connection.getInputStream()){
                byte[] data=in.readNBytes(MAX_BYTES+1);
                if(data.length==0||data.length>MAX_BYTES)throw new java.io.IOException("SETTLEMENT_SIZE_INVALID");
                return data;
            }
        }finally{connection.disconnect();}
    }
    static Optional<BigDecimal> parse(byte[] bytes,LocalDate expiry){return parse(bytes,expiry,"NIFTY");}
    /** Exact OPTIDX rows of one index symbol (as named in the NSE report, e.g. BANKNIFTY). */
    static Optional<BigDecimal> parse(byte[] bytes,LocalDate expiry,String symbol){
        if(symbol==null||!symbol.matches("[A-Z0-9&_-]{1,40}"))return Optional.empty();
        if(bytes==null||bytes.length==0||bytes.length>MAX_BYTES||expiry==null)return Optional.empty();
        String[] lines=new String(bytes,StandardCharsets.UTF_8).replace("\uFEFF","").split("\\R",-1);
        if(lines.length<2)return Optional.empty();
        // Fail closed if the official five-column format changes. Ignore no ambiguous rows.
        var header=Arrays.stream(fields(lines[0])).map(s->s.toUpperCase(Locale.ROOT).replaceAll("\\s+"," ")).toList();
        if(!HEADER.equals(header))return Optional.empty();
        BigDecimal price=null;
        for(int i=1;i<lines.length;i++){
            if(lines[i].isBlank())continue;
            var row=fields(lines[i]);
            if(row.length!=5)return Optional.empty();
            if(!"OPTIDX".equalsIgnoreCase(row[1])||!symbol.equalsIgnoreCase(row[2]))continue;
            var tradeDate=date(row[0]);var contractExpiry=date(row[3]);
            if(tradeDate==null||contractExpiry==null||!expiry.equals(tradeDate))return Optional.empty();
            if(!expiry.equals(contractExpiry))continue;
            try{
                var value=new BigDecimal(row[4]);
                if(value.signum()<=0||value.scale()>4||value.compareTo(new BigDecimal("10000000"))>=0)return Optional.empty();
                if(price!=null&&price.compareTo(value)!=0)return Optional.empty();
                price=value;
            }catch(NumberFormatException invalid){return Optional.empty();}
        }
        return Optional.ofNullable(price);
    }
    private static String[] fields(String line){
        return Arrays.stream(line.split(",",-1)).map(String::trim)
            .map(s->s.length()>=2&&s.startsWith("\"")&&s.endsWith("\"")?s.substring(1,s.length()-1).trim():s)
            .toArray(String[]::new);
    }
    private static LocalDate date(String raw){
        for(String pattern:List.of("uuuu-MM-dd","dd-MMM-uuuu","dd/MM/uuuu","dd-MM-uuuu","ddMMyyyy")){
            try{return LocalDate.parse(raw.toUpperCase(Locale.ROOT),new DateTimeFormatterBuilder().parseCaseInsensitive()
                    .appendPattern(pattern.equals("ddMMyyyy")?"ddMMuuuu":pattern).toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT));}
            catch(DateTimeParseException ignored){}
        }
        return null;
    }
}
