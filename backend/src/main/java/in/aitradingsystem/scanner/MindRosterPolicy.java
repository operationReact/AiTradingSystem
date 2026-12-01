package in.aitradingsystem.scanner;

import in.aitradingsystem.instrument.Instrument;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Research budget only; a selected stock receives no execution permission. */
public final class MindRosterPolicy {
    public static final int CEILING=1500;
    public static final int PRIORITY_MAX=250;
    public static final int ACTIVE_MAX=500;
    private MindRosterPolicy() {}
    public record Stock(Instrument instrument,int segmentRank,BigDecimal verifiedTurnover) {}
    public record Plan(List<Instrument> priority,List<Instrument> active,List<Instrument> discovery,List<Instrument> all) {}

    public static void validateLimits(int total,int nano,int other,int shortlist) {
        if (total<1 || total>CEILING || nano<0 || nano>500 || other<0 || other>250
                || shortlist<50 || shortlist>100)
            throw new IllegalStateException("Mind bounds: stocks 1..1500, nano 0..500, other 0..250, shortlist 50..100");
    }
    /** Input ordered by verified turnover, with a deterministic secondary order. */
    public static Plan plan(List<Stock> ranked,int limit) {
        if (limit<1 || limit>CEILING) throw new IllegalArgumentException("Invalid roster limit");
        List<Instrument> priority=new ArrayList<>(),active=new ArrayList<>(),discovery=new ArrayList<>(),all=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for (Stock stock:ranked) {
            if (all.size()>=limit) break;
            Instrument instrument=stock.instrument();
            if (!seen.add(instrument.tradingSymbol())) continue;
            all.add(instrument);
            boolean liquid=stock.verifiedTurnover()!=null && stock.verifiedTurnover().signum()>0;
            if (liquid && priority.size()<PRIORITY_MAX) priority.add(instrument);
            else if (liquid && active.size()<ACTIVE_MAX) active.add(instrument);
            else discovery.add(instrument);
        }
        return new Plan(List.copyOf(priority),List.copyOf(active),List.copyOf(discovery),List.copyOf(all));
    }
}
