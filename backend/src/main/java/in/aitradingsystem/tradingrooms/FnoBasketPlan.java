package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.util.List;

/** The requested structure is built from actual listed strikes, never guessed keys. */
final class FnoBasketPlan {
    private FnoBasketPlan() {}
    record Part(CustomerPaperFnoMarketController.Leg leg, BigDecimal strike, int lots) {}
    static List<Part> select(String strategy,List<CustomerPaperFnoMarketController.Strike> rows,BigDecimal anchor) {
        if(rows==null||anchor==null||anchor.signum()<=0) return List.of();
        var strikes=rows.stream().filter(s->s!=null&&s.strikePrice()!=null&&s.strikePrice().signum()>0)
            .sorted(java.util.Comparator.comparing(CustomerPaperFnoMarketController.Strike::strikePrice)).toList();
        if(strikes.size()<5) return List.of();
        int mid=0;
        for(int i=1;i<strikes.size();i++) if(strikes.get(i).strikePrice().subtract(anchor).abs()
                .compareTo(strikes.get(mid).strikePrice().subtract(anchor).abs())<0) mid=i;
        if(mid<2||mid+2>=strikes.size()) return List.of();
        var m=strikes.get(mid); var l=strikes.get(mid-1); var h=strikes.get(mid+1);
        var ll=strikes.get(mid-2); var hh=strikes.get(mid+2);
        if(ll.strikePrice().compareTo(l.strikePrice())>=0||l.strikePrice().compareTo(m.strikePrice())>=0
            ||m.strikePrice().compareTo(h.strikePrice())>=0||h.strikePrice().compareTo(hh.strikePrice())>=0)return List.of();
        return switch(strategy) {
            case "strategy.STR-181" -> List.of(ce(m,1));
            case "strategy.STR-182" -> List.of(pe(m,1));
            case "strategy.STR-183" -> List.of(ce(m,1),ce(h,-1));
            case "strategy.STR-184" -> List.of(pe(m,1),pe(l,-1));
            case "strategy.STR-185" -> List.of(pe(l,-1),pe(ll,1));
            case "strategy.STR-186" -> List.of(ce(h,-1),ce(hh,1));
            case "strategy.STR-187" -> List.of(pe(l,1));
            case "strategy.STR-188" -> List.of(ce(h,-1));
            case "strategy.STR-189" -> List.of(pe(l,1),ce(h,-1));
            case "strategy.STR-202" -> List.of(pe(ll,1),pe(l,-1),ce(h,-1),ce(hh,1));
            case "strategy.STR-192" -> List.of(ce(m,1),pe(m,1));
            case "strategy.STR-193" -> List.of(ce(h,1),pe(l,1));
            case "strategy.STR-194" -> List.of(ce(m,-1),pe(m,-1));
            case "strategy.STR-195" -> List.of(ce(h,-1),pe(l,-1));
            case "strategy.STR-196" -> List.of(pe(ll,1),pe(l,-1),ce(h,-1),ce(hh,1));
            case "strategy.STR-197" -> List.of(pe(l,1),pe(m,-1),ce(m,-1),ce(h,1));
            case "strategy.STR-198" -> List.of(ce(l,1),ce(m,-2),ce(h,1));
            case "experimental.CALL_BACKSPREAD" -> List.of(ce(m,-1),ce(h,2));
            case "experimental.PUT_BACKSPREAD" -> List.of(pe(m,-1),pe(l,2));
            // Broken-wing butterflies: the far wing skips one listed strike, so
            // net call/put quantity stays zero and expiry loss remains bounded.
            case "experimental.CALL_BROKEN_WING_BUTTERFLY" -> List.of(ce(l,1),ce(m,-2),ce(hh,1));
            case "experimental.PUT_BROKEN_WING_BUTTERFLY" -> List.of(pe(ll,1),pe(m,-2),pe(h,1));
            // 1x2 put ratio: one net short put. Bounded only at zero underlying,
            // so FnoBasketPayoff.maxLoss and the risk budget normally reject it
            // for index lots; it is never sized up to fit.
            case "strategy.STR-190" -> List.of(ce(m,1),ce(h,-2));
            case "strategy.STR-191" -> List.of(pe(m,1),pe(l,-2));
            default -> List.of();
        };
    }
    /** Choose actual fresh OTM shorts near 25 delta, with bounded listed
     * protective wings. Missing delta is not replaced with an ATM guess. */
    static List<Part> selectIntelligent(String strategy,List<CustomerPaperFnoMarketController.Strike> rows,BigDecimal anchor,java.time.Instant now){
        if(MindOptionEventForward.ID.equals(strategy))strategy="strategy.STR-196";
        if(!List.of("strategy.STR-195","strategy.STR-196").contains(strategy))return select(strategy,rows,anchor);
        if(rows==null||anchor==null||anchor.signum()<=0)return List.of();
        var sorted=rows.stream().filter(r->r!=null&&r.strikePrice()!=null&&r.strikePrice().signum()>0)
            .sorted(java.util.Comparator.comparing(CustomerPaperFnoMarketController.Strike::strikePrice)).toList();
        var call=MindOptionIntelligence.deltaRow(sorted,true,anchor,now);
        var put=MindOptionIntelligence.deltaRow(sorted,false,anchor,now);
        if(call==null||put==null)return List.of();
        if("strategy.STR-195".equals(strategy))return List.of(ce(call,-1),pe(put,-1));
        int c=sorted.indexOf(call),p=sorted.indexOf(put);
        if(c+1>=sorted.size()||p<1)return List.of();
        var upper=sorted.get(c+1); var lower=sorted.get(p-1);
        if(upper.strikePrice().compareTo(call.strikePrice())<=0||lower.strikePrice().compareTo(put.strikePrice())>=0)return List.of();
        return List.of(pe(lower,1),pe(put,-1),ce(call,-1),ce(upper,1));
    }

    /** Near short and farther long of the same option type, matched by listed strikes.
     * No fabricated contract key or inferred far-expiry identity. */
    static List<Part> crossExpiry(String strategy,List<CustomerPaperFnoMarketController.Strike> near,
            List<CustomerPaperFnoMarketController.Strike> far,BigDecimal anchor){
        if(near==null||far==null||anchor==null||anchor.signum()<=0)return List.of();
        var rows=near.stream().filter(r->r!=null&&r.strikePrice()!=null&&r.strikePrice().signum()>0)
            .sorted(java.util.Comparator.comparing(CustomerPaperFnoMarketController.Strike::strikePrice)).toList();
        if(rows.size()<3)return List.of();
        int m=0;for(int i=1;i<rows.size();i++)
            if(rows.get(i).strikePrice().subtract(anchor).abs().compareTo(rows.get(m).strikePrice().subtract(anchor).abs())<0)m=i;
        if(m==0||m==rows.size()-1)return List.of();
        boolean put="experimental.PUT_DIAGONAL".equals(strategy);
        boolean diagonal=put||"strategy.STR-200".equals(strategy);
        if(!diagonal&&!"strategy.STR-199".equals(strategy))return List.of();
        var shortRow=diagonal?rows.get(put?m-1:m+1):rows.get(m);
        var target=diagonal?rows.get(put?m+1:m-1):rows.get(m);
        if(diagonal&&shortRow.strikePrice().compareTo(target.strikePrice())==0)return List.of();
        var farRows=far.stream().filter(r->r!=null&&r.strikePrice()!=null&&r.strikePrice().compareTo(target.strikePrice())==0).toList();
        if(farRows.size()!=1)return List.of();
        return put?List.of(pe(shortRow,-1),pe(farRows.getFirst(),1)):List.of(ce(shortRow,-1),ce(farRows.getFirst(),1));
    }
    private static Part ce(CustomerPaperFnoMarketController.Strike s,int n){return new Part(s.call(),s.strikePrice(),n);}
    private static Part pe(CustomerPaperFnoMarketController.Strike s,int n){return new Part(s.put(),s.strikePrice(),n);}
}
