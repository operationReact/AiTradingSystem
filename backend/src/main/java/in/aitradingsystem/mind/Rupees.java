package in.aitradingsystem.mind;

/** Whole rupees with Indian digit grouping, for text shown to the owner. */
public final class Rupees {
    private Rupees() {}
    public static String of(long paise) {
        long whole = Math.round(paise / 100.0);
        String digits = Long.toString(Math.abs(whole));
        int head = Math.max(0, digits.length() - 3);
        String grouped = head == 0 ? digits
            : digits.substring(0, head).replaceAll("(?<=\\d)(?=(\\d\\d)+$)", ",") + "," + digits.substring(head);
        return (whole < 0 ? "-" : "") + "₹" + grouped;
    }
}
