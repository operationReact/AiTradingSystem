package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.provider.upstox.UpstoxFnoInstrumentUniverse;
import java.time.LocalDate;
import java.util.*;

/**
 * Option underlyings discovered from the Upstox BOD instrument master: every
 * underlying with listed CE/PE contracts, its actual expiries and lot sizes.
 * Nothing is hard-coded: no expiry schedule, lot size or symbol list.
 */
final class MindOptionUnderlyings {
    private MindOptionUnderlyings() {}

    record Underlying(String underlyingKey,String symbol,String kind,String settlement,
                      List<LocalDate> expiries,Map<LocalDate,Integer> lotSizeByExpiry,int listedOptions,String status) {}

    static List<Underlying> summarize(Collection<UpstoxFnoInstrumentUniverse.Contract> contracts,LocalDate today){
        if(contracts==null||today==null)return List.of();
        Map<String,List<UpstoxFnoInstrumentUniverse.Contract>> by=new TreeMap<>();
        for(var c:contracts){
            if(c==null||c.underlyingKey()==null||c.expiry()==null||c.expiry().isBefore(today)
                    ||!("CE".equals(c.type())||"PE".equals(c.type())))continue;
            by.computeIfAbsent(c.underlyingKey(),k->new ArrayList<>()).add(c);
        }
        List<Underlying> out=new ArrayList<>();
        by.forEach((key,list)->{
            var symbols=new TreeSet<String>();
            Map<LocalDate,Set<Integer>> lots=new TreeMap<>();
            for(var c:list){
                if(c.underlyingSymbol()!=null)symbols.add(c.underlyingSymbol());
                lots.computeIfAbsent(c.expiry(),d->new TreeSet<>()).add(c.lotSize());
            }
            Map<LocalDate,Integer> lotByExpiry=new TreeMap<>();
            boolean consistent=symbols.size()==1;
            for(var e:lots.entrySet()){
                if(e.getValue().size()!=1){consistent=false;continue;}
                lotByExpiry.put(e.getKey(),e.getValue().iterator().next());
            }
            boolean index=key.startsWith("NSE_INDEX|")||key.startsWith("BSE_INDEX|");
            out.add(new Underlying(key,symbols.size()==1?symbols.first():null,index?"INDEX":"STOCK",
                index?"CASH":"PHYSICAL",List.copyOf(lots.keySet()),Collections.unmodifiableMap(lotByExpiry),list.size(),
                consistent?"LISTED":"AMBIGUOUS_SYMBOL_OR_LOT"));
        });
        return List.copyOf(out);
    }
}
