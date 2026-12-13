package in.aitradingsystem.scanner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Current-session identity evidence only. No historical alias or listing
 * records are created: a daily MIS file does not attest a listing's original
 * listing date. Exact exchange-token and symbol agreement with the current
 * active MintTick catalogue is required; ambiguous matches are excluded.
 * Source-use rights and connection quotas are separate activation gates.
 */
@Service
public class MindLiveCurrentRoster {
    private static final URI MIS=URI.create("https://assets.upstox.com/market-quote/instruments/exchange/NSE_MIS.json.gz");
    private static final int MAX_COMPRESSED=16*1024*1024, MAX_UNCOMPRESSED=64*1024*1024;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ObjectMapper json=new ObjectMapper();

    public record CatalogueRow(long id,String token,String symbol,UUID version){}
    private record Identity(String token,String symbol){}
    public record Snapshot(Instant publishedAt,Instant checkedAt,String sourceSha256,int eligible,
            Map<String,MindLiveBarAggregator.Listing> listings) {
        public Snapshot { listings=Map.copyOf(listings); }
        public int matched(){return listings.size();}
        public int unmatched(){return eligible-matched();}
    }

    public MindLiveCurrentRoster(JdbcTemplate jdbc,Clock clock){this.jdbc=jdbc;this.clock=clock;}

    public Snapshot snapshot(){
        HttpURLConnection connection=null;
        try{
            connection=(HttpURLConnection)MIS.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);connection.setReadTimeout(15000);
            if(connection.getResponseCode()!=200)throw new IllegalStateException("MIS source unavailable");
            String modified=connection.getHeaderField("Last-Modified");
            if(modified==null)throw new IllegalStateException("MIS publication time unavailable");
            Instant published=ZonedDateTime.parse(modified,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            byte[] raw;
            try(var input=connection.getInputStream()){raw=input.readNBytes(MAX_COMPRESSED+1);}
            if(raw.length>MAX_COMPRESSED)throw new IllegalStateException("MIS source too large");
            byte[] body;
            try(var gzip=new GZIPInputStream(new ByteArrayInputStream(raw))){body=gzip.readNBytes(MAX_UNCOMPRESSED+1);}
            if(body.length>MAX_UNCOMPRESSED)throw new IllegalStateException("MIS expanded source too large");
            var rows=jdbc.query("""
                SELECT i.instrument_id,i.symbol_token,i.trading_symbol,i.catalogue_version
                FROM instrument_master i JOIN instrument_catalogue_state s
                ON s.singleton_id=1 AND s.active_version=i.catalogue_version
                WHERE i.active AND i.exchange='NSE' AND i.exchange_segment='NSE_CM'
                AND i.trading_symbol LIKE '%-EQ'
                AND (coalesce(i.instrument_type,'')='' OR upper(i.instrument_type)='EQ')
                """,(rs,n)->new CatalogueRow(rs.getLong("instrument_id"),rs.getString("symbol_token"),
                    rs.getString("trading_symbol"),rs.getObject("catalogue_version",UUID.class)));
            String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
            return match(json.readTree(body),rows,published,clock.instant(),digest);
        }catch(Exception ex){
            // No upstream URLs, payloads or database exception detail returned to callers.
            throw new IllegalStateException("Current Upstox MIS evidence unavailable");
        }finally{if(connection!=null)connection.disconnect();}
    }

    static Snapshot match(JsonNode source,List<CatalogueRow> catalogue,Instant published,
            Instant checked,String digest){
        if(source==null||!source.isArray()||source.size()>30000||catalogue==null
                ||published==null||checked==null||published.isAfter(checked)
                ||published.isBefore(checked.minus(Duration.ofDays(3)))||digest==null
                ||!digest.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("invalid or stale roster evidence");
        Map<String,Set<Identity>> eligible=new HashMap<>();
        for(var row:source){
            if(!"NSE_EQ".equals(row.path("segment").asText())||!"EQ".equals(row.path("instrument_type").asText()))continue;
            String key=row.path("instrument_key").asText(),token=row.path("exchange_token").asText(),symbol=row.path("trading_symbol").asText();
            if(!key.matches("NSE_EQ\\|IN[A-Z0-9]{10}")||!token.matches("[0-9]{1,20}")||symbol.isBlank())continue;
            if(!symbol.endsWith("-EQ"))symbol+="-EQ";
            eligible.computeIfAbsent(key,k->new HashSet<>()).add(new Identity(token,symbol));
        }
        Map<Identity,List<CatalogueRow>> byIdentity=new HashMap<>();
        for(var row:catalogue){
            if(row!=null&&row.id()>0&&row.token()!=null&&row.symbol()!=null&&row.version()!=null)
                byIdentity.computeIfAbsent(new Identity(row.token(),row.symbol()),k->new java.util.ArrayList<>()).add(row);
        }
        Map<String,MindLiveBarAggregator.Listing> matches=new HashMap<>();
        Map<Long,Integer> idCounts=new HashMap<>();
        for(var entry:eligible.entrySet()){
            if(entry.getValue().size()!=1)continue;
            var candidates=byIdentity.get(entry.getValue().iterator().next());
            if(candidates==null||candidates.size()!=1)continue;
            var row=candidates.getFirst();
            matches.put(entry.getKey(),new MindLiveBarAggregator.Listing(row.id(),row.symbol(),row.token(),row.version()));
            idCounts.merge(row.id(),1,Integer::sum);
        }
        matches.entrySet().removeIf(e->idCounts.get(e.getValue().instrumentId())!=1);
        if(matches.isEmpty()||matches.size()>1500)throw new IllegalArgumentException("empty or over-capacity verified roster");
        return new Snapshot(published,checked,digest,eligible.size(),matches);
    }
}
