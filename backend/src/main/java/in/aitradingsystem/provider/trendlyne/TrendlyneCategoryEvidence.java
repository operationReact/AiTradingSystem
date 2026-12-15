package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Bounded extraction of the named sections observed in real read-only MCP
 * responses. Heterogeneous research text remains text, not invented numerical
 * signals. Never logs or persists a provider response. */
final class TrendlyneCategoryEvidence {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final Pattern SECTION=Pattern.compile("^([A-Za-z][A-Za-z0-9_]*):(?:\\s+(.*))?$");
    private static final Pattern PARTIAL=Pattern.compile("(?im)^\\s*isCurtail(?:ed)?:\\s*true\\s*$");
    record Evidence(Map<String,String> sections, Map<String,JsonNode> tables, boolean partial) {}
    private TrendlyneCategoryEvidence() {}

    static Evidence extract(TrendlyneCategoryResearchService.Category category, String subject, JsonNode payload) {
        if (payload == null || payload.isNull() || payload.toString().length()>300_000) throw invalid();
        if (category==TrendlyneCategoryResearchService.Category.PARAMETER_SEARCH) {
            var rows=payload.path("data");
            if (!"success".equals(payload.path("status").asText()) || !rows.isArray()) throw invalid();
            for (var row:rows)
                if (!row.path("parameter").asText("").matches("[A-Za-z0-9_.&-]{1,128}")
                        || !row.path("helping_text").isTextual()) throw invalid();
            return new Evidence(Map.of(),Map.of("parameters",rows.deepCopy()),false);
        }
        if (category==TrendlyneCategoryResearchService.Category.DOCUMENTS
            || category==TrendlyneCategoryResearchService.Category.SEMANTIC_STOCKS) {
            if (!payload.path("markdown_data").isTextual()) throw invalid();
            String markdown=payload.path("markdown_data").asText();
            if (markdown.startsWith("\"")) {
                try {
                    var parsed=JSON.readTree(markdown);
                    if (!parsed.isTextual()) throw invalid();
                    markdown=parsed.asText();
                } catch (Exception e) { throw invalid(); }
            }
            if (markdown.isBlank() || markdown.length()>200_000) throw invalid();
            // Semantic search may return additional securities. These documents
            // are research context only; never normalize them into stock metrics.
            return new Evidence(Map.of("markdown_data",markdown),Map.of(),false);
        }
        if (!payload.isTextual()) throw invalid();
        String text=payload.asText();
        Map<String,String> sections=sections(text);
        if (sections.containsKey("status") && !"success".equalsIgnoreCase(sections.get("status").strip()))
            throw invalid();
        var expected=switch(category) {
            case ENTITY_SEARCH -> Set.of("data");
            case OVERVIEW -> Set.of("technicalData","fundamentalData","forcasterData","brokerSummaryData","stockData",
                "stockHeaders","summaryData","SWOTData","investmentChecklist","corporateInfo","buySellData","pe_valuation_data");
            case TECHNICAL -> Set.of("stockData","stockHeaders","priceAnalysis","momentumData","technicals",
                "movingAverages","candlesticks","volume","pivotData","betaValues");
            case NEWS -> Set.of("newsList");
            case EVENTS -> Set.of("stockData","stockHeaders","bonus","split","rights","dividend","boardMeeting");
            case SHAREHOLDING -> Set.of("stockData","stockHeaders","summaryData","chartData","insights",
                "PromoterData","InstitutionalData","PublicData","categoryList");
            case INSIDER,BULK_BLOCK -> Set.of("stockData","stockHeaders","tableData","tableHeaders","extraHeaders","insight");
            case INDEX_UNDERLYING -> Set.of("underlyingData");
            default -> throw invalid();
        };
        var required=switch(category) {
            case ENTITY_SEARCH -> Set.of("data");
            case OVERVIEW -> Set.of("stockData","stockHeaders","fundamentalData","technicalData");
            case TECHNICAL -> Set.of("stockData","stockHeaders","technicals");
            case NEWS -> Set.of("newsList");
            case EVENTS -> Set.of("stockData","stockHeaders","dividend");
            case SHAREHOLDING -> Set.of("stockData","stockHeaders","summaryData");
            case INSIDER,BULK_BLOCK -> Set.of("stockData","stockHeaders","tableData","tableHeaders");
            case INDEX_UNDERLYING -> Set.of("underlyingData");
            default -> throw invalid();
        };
        if (!sections.keySet().containsAll(required)) throw invalid();
        if (required.contains("stockData")) verifyStock(sections,subject);
        var tables=new LinkedHashMap<String,JsonNode>();
        boolean partial=PARTIAL.matcher(text).find();
        if (category==TrendlyneCategoryResearchService.Category.ENTITY_SEARCH) {
            var rows=pipeRows(sections.get("data"),"nse_code",null);
            tables.put("entities",rows.rows()); partial|=rows.partial();
        }
        if (category==TrendlyneCategoryResearchService.Category.NEWS) {
            var rows=pipeRows(sections.get("newsList"),"NSEcode",subject);
            tables.put("news",rows.rows()); partial|=rows.partial();
        }
        if (category==TrendlyneCategoryResearchService.Category.SHAREHOLDING)
            tables.put("summaryData",jsonRows(sections.get("summaryData")));
        if (category==TrendlyneCategoryResearchService.Category.INSIDER
            || category==TrendlyneCategoryResearchService.Category.BULK_BLOCK) {
            var rows=jsonRows(sections.get("tableData"));
            tables.put("transactions",rows);
            // Provider explicitly caps these categories at 200; do not imply full
            // history if that cap is reached even without the curtailment flag.
            partial|=rows.size()>=200;
        }
        if (category==TrendlyneCategoryResearchService.Category.INDEX_UNDERLYING) {
            String section=sections.get("underlyingData");
            if (!Pattern.compile("(?m)^\\s*symbol:\\s*"+Pattern.quote(subject)+"\\s*$").matcher(section).find())
                throw invalid();
            var data=JSON.createObjectNode().put("symbol",subject);
            for (String key:List.of("ltp","pcroi","pcrvol","ivix")) {
                var match=Pattern.compile("(?m)^\\s*"+key+":\\s*([+-]?\\d+(?:\\.\\d+)?)\\s*$").matcher(section);
                if (match.find()) {
                    var value=new java.math.BigDecimal(match.group(1));
                    if (match.find()) throw invalid();
                    data.put(key,value);
                }
            }
            if (!data.has("ltp")) throw invalid();
            var time=Pattern.compile("(?m)^\\s*updated:\\s*(\\S+)\\s*$").matcher(section);
            if (time.find()) {
                try { data.put("updated",java.time.OffsetDateTime.parse(time.group(1)).toString()); }
                catch (java.time.format.DateTimeParseException e) { throw invalid(); }
            }
            tables.put("underlying",data);
        }
        var selected=new LinkedHashMap<String,String>();
        for(var entry:sections.entrySet())
            if(expected.contains(entry.getKey())) selected.put(entry.getKey(),entry.getValue());
        return new Evidence(Map.copyOf(selected),Map.copyOf(tables),partial);
    }

    private static Map<String,String> sections(String text) {
        var result=new LinkedHashMap<String,StringBuilder>();
        String key=null;
        for (String line:text.split("\\R",-1)) {
            var match=SECTION.matcher(line);
            if (match.matches()) {
                key=match.group(1);
                if (result.containsKey(key) || result.size()>=256) throw invalid();
                result.put(key,new StringBuilder(match.group(2)==null?"":match.group(2)));
            } else if (key!=null) result.get(key).append('\n').append(line);
            else if(!line.isBlank()) throw invalid();
        }
        var out=new LinkedHashMap<String,String>();
        result.forEach((k,v)->out.put(k,v.toString().strip()));
        return out;
    }

    private static void verifyStock(Map<String,String> sections,String subject) {
        String body=sections.get("stockData");
        var match=Pattern.compile("(?m)^\\s*NSEcode:\\s*(\\S+)\\s*$").matcher(body);
        if (match.find()) {
            if (!subject.equals(match.group(1)) || match.find()) throw invalid();
            return;
        }
        var headers=sections.get("stockHeaders").split("\\R");
        if(headers.length<2) throw invalid();
        var header=split(headers[0]);
        int name=header.indexOf("unique_name"), index=-1;
        if(name<0) throw invalid();
        int rowIndex=0;
        for (int i=1;i<headers.length;i++) {
            if(headers[i].isBlank()) continue;
            var row=split(headers[i]);
            if(row.size()<=name) throw invalid();
            if ("NSEcode".equals(row.get(name))) {
                if(index>=0) throw invalid();
                index=rowIndex;
            }
            rowIndex++;
        }
        if(index<0) throw invalid();
        var first=body.split("\\R",2)[0].split(",",-1);
        if(index>=first.length || !subject.equals(first[index].strip())) throw invalid();
    }

    private record PipeRows(JsonNode rows,boolean partial) {}
    private static PipeRows pipeRows(String body,String symbolHeader,String expectedSymbol) {
        var result=JSON.createArrayNode();
        if("[]".equals(body.strip())) return new PipeRows(result,false);
        String[] lines=body.split("\\R");
        if(lines.length<1) throw invalid();
        var header=split(lines[0]);
        int symbol=header.indexOf(symbolHeader);
        if(symbol<0 || new java.util.HashSet<>(header).size()!=header.size()) throw invalid();
        boolean partial=false;
        for(int i=1;i<lines.length;i++) {
            if(lines[i].isBlank()) continue;
            var cells=split(lines[i]);
            if(cells.size()!=header.size()) { partial=true; continue; }
            if(expectedSymbol!=null && !expectedSymbol.equals(cells.get(symbol))) throw invalid();
            if(!cells.get(symbol).matches("[A-Za-z0-9_.&-]{1,128}")) { partial=true; continue; }
            var row=result.addObject();
            for(int j=0;j<header.size();j++) row.put(header.get(j),cells.get(j));
        }
        if(result.isEmpty() && partial) throw invalid();
        return new PipeRows(result,partial);
    }

    private static List<String> split(String line) {
        return java.util.Arrays.stream(line.strip().split("\\|",-1)).map(String::strip).toList();
    }

    private static JsonNode jsonRows(String body) {
        String text=body.strip();
        if("[]".equals(text)) return JSON.createArrayNode();
        try {
            // The wire format contains comma-separated JSON row arrays, without
            // an outer array. No guessing or delimiter splitting within strings.
            JsonNode rows=JSON.readTree("["+text+"]");
            if (!rows.isArray() || rows.size()>2000) throw invalid();
            for(var row:rows) if(!row.isArray()) throw invalid();
            return rows;
        } catch(Exception e) { throw invalid(); }
    }
    private static IllegalStateException invalid() { return new IllegalStateException("Unverified category response"); }
}
