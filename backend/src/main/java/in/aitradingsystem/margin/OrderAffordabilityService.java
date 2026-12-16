package in.aitradingsystem.margin;

import com.fasterxml.jackson.databind.JsonNode;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import in.aitradingsystem.provider.upstox.UpstoxApiClient.MarginInstrument;
import in.aitradingsystem.provider.upstox.UpstoxApiClient.UpstoxProviderException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Advisory pre-trade affordability for one intraday order, from the customer's own broker session.
 *
 * <p>Values come only from official broker responses. A field the broker did not return is reported as
 * unavailable, never as zero. Upstox is the only broker with a verified margin and charges contract in this
 * release; Angel One is reported as unsupported and no Angel One value is produced.
 *
 * <p>This service never places, modifies or authorizes an order. Broker-side margin checks at submission remain
 * the authority for whether an order is accepted.
 */
@Service
public class OrderAffordabilityService {
    static final String ANGEL_ONE_REASON = "ANGEL_ONE_MARGIN_CHARGES_CONTRACT_NOT_VERIFIED";
    static final String ACTUAL_CHARGES_STATUS = "UNSUPPORTED_TRADE_CHARGES_CONTRACT_NOT_VERIFIED";
    static final String SIZING_NOTE = "Margin is scaled linearly from the broker's required margin for the requested "
            + "quantity. The broker re-checks margin at submission, so this is an estimate.";
    private static final Set<String> PRODUCTS = Set.of("I");
    private static final Set<String> SIDES = Set.of("BUY", "SELL");

    private final CustomerUpstoxOAuthService upstox;
    private final Clock clock;

    public OrderAffordabilityService(CustomerUpstoxOAuthService upstox, Clock clock) {
        this.upstox = upstox;
        this.clock = clock;
    }

    public enum Broker { UPSTOX, ANGEL_ONE }

    public enum Status {
        AFFORDABLE, INSUFFICIENT_MARGIN, RISK_LIMIT_EXCEEDED,
        FUNDS_UNAVAILABLE, MARGIN_UNAVAILABLE, BROKER_UNSUPPORTED
    }

    public enum ChargesStatus { ESTIMATED, UNAVAILABLE, BROKER_UNSUPPORTED }

    /**
     * @param stopPrice optional stop; with {@code riskBudget} it bounds quantity by risk per share
     * @param riskBudget optional maximum loss in currency units if the stop is hit
     */
    public record Request(Broker broker, String instrumentKey, int quantity, int lotSize, String product,
                          String transactionType, BigDecimal price, BigDecimal stopPrice, BigDecimal riskBudget) {}

    /** Estimated charges exactly as the broker reports them. A null component was not returned. */
    public record Charges(BigDecimal brokerage, BigDecimal gst, BigDecimal stt, BigDecimal stampDuty,
                          BigDecimal exchangeTransaction, BigDecimal clearing, BigDecimal ipft,
                          BigDecimal sebiTurnover, BigDecimal total) {}

    /**
     * @param availableMargin null when the broker did not return it
     * @param requiredMargin null when the broker did not return it
     * @param shortfall null unless both margin values are known
     * @param maxAffordableQuantity null when no limit can be determined from broker data
     */
    public record Result(Broker broker, Status status, String reasonCode, Instant fetchedAt,
                         BigDecimal availableMargin, BigDecimal requiredMargin, BigDecimal shortfall,
                         int requestedQuantity, Integer maxAffordableQuantity, String sizingNote,
                         ChargesStatus chargesStatus, String chargesReasonCode, Charges estimatedCharges,
                         String actualChargesStatus) {}

    public Result assess(UUID customerId, Request request) {
        Objects.requireNonNull(customerId, "customer is required");
        validate(request);
        Instant now = clock.instant();
        if (request.broker() != Broker.UPSTOX) {
            return new Result(request.broker(), Status.BROKER_UNSUPPORTED, ANGEL_ONE_REASON, now,
                null, null, null, request.quantity(), null, null,
                ChargesStatus.BROKER_UNSUPPORTED, ANGEL_ONE_REASON, null, ACTUAL_CHARGES_STATUS);
        }

        // Funds and margin are read independently so one failure does not hide the other.
        BigDecimal available = null;
        String fundsCode = null;
        Instant fetchedAt = now;
        try {
            var funds = upstox.funds(customerId);
            fetchedAt = funds.fetchedAt();
            if (!fresh(funds)) fundsCode = "UPSTOX_FUNDS_STALE_OR_UNVERIFIED";
            else {
                available = number(funds.data(), "equity", "available_margin");
                if (available == null) fundsCode = "UPSTOX_FUNDS_FIELD_MISSING";
            }
        } catch (UpstoxProviderException ex) {
            fundsCode = ex.code();
        }

        BigDecimal required = null;
        String marginCode = null;
        Instant marginFetchedAt = null;
        try {
            var margin = upstox.orderMargin(customerId, new MarginInstrument(request.instrumentKey(),
                request.quantity(), request.product(), request.transactionType(), request.price()));
            marginFetchedAt = margin.fetchedAt();
            if (!fresh(margin)) marginCode = "UPSTOX_MARGIN_STALE_OR_UNVERIFIED";
            else {
                required = number(margin.data(), "required_margin");
                if (required == null) marginCode = "UPSTOX_MARGIN_FIELD_MISSING";
                else if (required.signum()<=0) { required=null; marginCode="UPSTOX_MARGIN_NONPOSITIVE"; }
            }
        } catch (UpstoxProviderException ex) {
            marginCode = ex.code();
        }

        Charges charges = null;
        ChargesStatus chargesStatus = ChargesStatus.UNAVAILABLE;
        String chargesCode = null;
        try {
            var brokerage = upstox.brokerageCharges(customerId, request.instrumentKey(), request.quantity(),
                request.product(), request.transactionType(), request.price());
            charges = fresh(brokerage) ? charges(brokerage.data().get("charges")) : null;
            if (charges == null) {
                chargesCode = "UPSTOX_CHARGES_FIELD_MISSING";
            } else {
                chargesStatus = ChargesStatus.ESTIMATED;
            }
        } catch (UpstoxProviderException ex) {
            chargesCode = ex.code();
        }

        // Recheck freshness at the end of all three calls, not only at receipt.
        Instant completed=clock.instant();
        if(fundsCode==null&&!current(fetchedAt,completed)){
            available=null;fundsCode="UPSTOX_FUNDS_STALE_OR_UNVERIFIED";
        }
        if(marginCode==null&&!current(marginFetchedAt,completed)){
            required=null;marginCode="UPSTOX_MARGIN_STALE_OR_UNVERIFIED";
        }
        BigDecimal shortfall = null;
        Integer maxByMargin = null;
        if (available != null && required != null) {
            shortfall = required.compareTo(available) > 0 ? required.subtract(available) : BigDecimal.ZERO;
            maxByMargin = maxQuantityForMargin(available, required, request.quantity(), request.lotSize());
        }
        Integer maxByRisk = maxQuantityForRisk(request);
        Integer max = minKnown(maxByMargin, maxByRisk);

        Status status;
        String reason = null;
        if (fundsCode != null) {
            status = Status.FUNDS_UNAVAILABLE;
            reason = fundsCode;
        } else if (marginCode != null) {
            status = Status.MARGIN_UNAVAILABLE;
            reason = marginCode;
        } else if (required.compareTo(available) > 0) {
            status = Status.INSUFFICIENT_MARGIN;
            reason = "REQUIRED_MARGIN_EXCEEDS_AVAILABLE_MARGIN";
        } else if (maxByRisk != null && maxByRisk < request.quantity()) {
            status = Status.RISK_LIMIT_EXCEEDED;
            reason = "REQUESTED_QUANTITY_EXCEEDS_RISK_BUDGET";
        } else {
            status = Status.AFFORDABLE;
        }
        return new Result(request.broker(), status, reason, fetchedAt, available, required, shortfall,
            request.quantity(), max, SIZING_NOTE, chargesStatus,
            chargesStatus == ChargesStatus.ESTIMATED ? null : chargesCode, charges, ACTUAL_CHARGES_STATUS);
    }

    private boolean fresh(CustomerUpstoxOAuthService.AccountData data){
        return data!=null&&"UPSTOX".equals(data.provider())&&data.data()!=null&&data.data().isObject()
                &&current(data.fetchedAt(),clock.instant());
    }
    private static boolean current(Instant fetched,Instant now){
        return fetched!=null&&!fetched.isAfter(now)&&!fetched.isBefore(now.minusSeconds(30));
    }
    private static void validate(Request r) {
        Objects.requireNonNull(r, "request is required");
        if (r.broker() == null) throw new IllegalArgumentException("broker is required");
        if (r.instrumentKey() == null || !r.instrumentKey().matches("[A-Z_]+\\|[A-Za-z0-9]{1,40}")) {
            throw new IllegalArgumentException("instrumentKey must look like NSE_EQ|<isin or token>");
        }
        if (r.quantity() < 1) throw new IllegalArgumentException("quantity must be at least 1");
        if (r.lotSize() < 1) throw new IllegalArgumentException("lotSize must be at least 1");
        if (r.quantity() % r.lotSize() != 0) throw new IllegalArgumentException("quantity must be a multiple of lotSize");
        if (r.product() == null || !PRODUCTS.contains(r.product())) {
            throw new IllegalArgumentException("only intraday product I is supported");
        }
        if (r.transactionType() == null || !SIDES.contains(r.transactionType())) {
            throw new IllegalArgumentException("transactionType must be BUY or SELL");
        }
        if (r.price() == null || r.price().signum() <= 0) throw new IllegalArgumentException("price must be positive");
        if ((r.stopPrice() == null) != (r.riskBudget() == null)) {
            throw new IllegalArgumentException("stopPrice and riskBudget must be supplied together");
        }
        if (r.stopPrice() != null) {
            if (r.stopPrice().signum() <= 0) throw new IllegalArgumentException("stopPrice must be positive");
            if (r.riskBudget().signum() <= 0) throw new IllegalArgumentException("riskBudget must be positive");
        }
    }

    /** Largest lot-multiple quantity whose margin, scaled linearly, fits the available margin. */
    static Integer maxQuantityForMargin(BigDecimal available, BigDecimal required, int quantity, int lotSize) {
        if (required.signum() <= 0) return null;
        if (required.compareTo(available) <= 0) return quantity;
        BigDecimal units = available.multiply(BigDecimal.valueOf(quantity))
            .divide(required, 0, RoundingMode.DOWN);
        return lotFloor(units.max(BigDecimal.ZERO).intValueExact(), lotSize);
    }

    /** Largest lot-multiple quantity whose loss at the stop stays within the risk budget. */
    static Integer maxQuantityForRisk(Request r) {
        if (r.stopPrice() == null) return null;
        BigDecimal riskPerShare = r.price().subtract(r.stopPrice()).abs();
        if (riskPerShare.signum() == 0) return 0;
        BigDecimal units = r.riskBudget().divide(riskPerShare, 0, RoundingMode.DOWN);
        return lotFloor(units.min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValueExact(), r.lotSize());
    }

    private static int lotFloor(int units, int lotSize) {
        return (units / lotSize) * lotSize;
    }

    private static Integer minKnown(Integer a, Integer b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.min(a, b);
    }

    private static Charges charges(JsonNode node) {
        if (node == null || !node.isObject()) return null;
        BigDecimal total = number(node, "total");
        if (total == null) return null;
        return new Charges(
            number(node, "brokerage"),
            number(node, "taxes", "gst"),
            number(node, "taxes", "stt"),
            number(node, "taxes", "stamp_duty"),
            number(node, "other_charges", "transaction"),
            number(node, "other_charges", "clearing"),
            number(node, "other_charges", "ipft"),
            number(node, "other_charges", "sebi_turnover"),
            total);
    }

    private static BigDecimal number(JsonNode root, String... path) {
        JsonNode cursor = root;
        for (String segment : path) {
            if (cursor == null) return null;
            cursor = cursor.get(segment);
        }
        return cursor != null && cursor.isNumber() ? cursor.decimalValue() : null;
    }
}
