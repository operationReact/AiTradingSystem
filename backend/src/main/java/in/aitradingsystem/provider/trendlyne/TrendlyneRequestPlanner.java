package in.aitradingsystem.provider.trendlyne;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Pure request planning for documented Trendlyne stock-parameter limits.
 * This class neither fetches nor stores provider data. Usage must be supplied
 * from an authoritative account-wide counter; estimates are not a quota ledger.
 */
public final class TrendlyneRequestPlanner {
    public static final int STOCKS_PER_CALL = 10;
    public static final int PARAMETERS_PER_CALL = 50;
    public enum Plan {
        PRO(400, 2000), MAX(1000, 10000);
        public final int dailyLimit, monthlyLimit;
        Plan(int daily, int monthly) { dailyLimit = daily; monthlyLimit = monthly; }
    }
    public record Batch(List<String> stocks, List<String> parameters) {}
    public record Budget(int remainingToday, int remainingMonth, int reserve) {
        public Budget {
            if (remainingToday < 0 || remainingMonth < 0 || reserve < 0)
                throw new IllegalArgumentException("Invalid budget");
        }
        public int available() {
            return Math.max(0, Math.min(remainingToday, remainingMonth) - reserve);
        }
    }
    public static Budget budget(Plan plan, int usedToday, int usedMonth, int reserve) {
        if (plan == null || usedToday < 0 || usedMonth < usedToday)
            throw new IllegalArgumentException("Invalid usage");
        return new Budget(Math.max(0, plan.dailyLimit - usedToday),
            Math.max(0, plan.monthlyLimit - usedMonth), reserve);
    }
    public record Schedule(List<Batch> batches, long totalRequired, long deferred) {}
    private static List<String> unique(List<String> input) {
        if (input == null) throw new IllegalArgumentException("Missing identifiers");
        var values = new LinkedHashSet<String>();
        for (String v : input) {
            if (v == null || v.isBlank()) throw new IllegalArgumentException("Invalid identifier");
            values.add(v.strip());
        }
        return List.copyOf(values);
    }
    /** Stock order is caller-provided priority; duplicate identifiers do not consume extra calls. */
    public static Schedule plan(List<String> stocks, List<String> parameters, Budget budget) {
        var symbols = unique(stocks);
        var metrics = unique(parameters);
        if (budget == null) throw new IllegalArgumentException("Missing budget");
        long needed = ((symbols.size() + 9L)/10) * ((metrics.size() + 49L)/50);
        var batches = new ArrayList<Batch>();
        int capacity = budget.available();
        outer: for (int i = 0; i < symbols.size(); i += STOCKS_PER_CALL) {
            for (int j = 0; j < metrics.size(); j += PARAMETERS_PER_CALL) {
                if (batches.size() >= capacity) break outer;
                batches.add(new Batch(List.copyOf(symbols.subList(i, Math.min(i+STOCKS_PER_CALL,symbols.size()))),
                    List.copyOf(metrics.subList(j, Math.min(j+PARAMETERS_PER_CALL, metrics.size())))));
            }
        }
        return new Schedule(List.copyOf(batches), needed, needed - batches.size());
    }
}
