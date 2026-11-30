package in.aitradingsystem.certification;

/**
 * Server-enforced execution context. The context is decided by the SERVER from the code path that is
 * running (scheduled worker, owner-initiated controlled run, research job, live proposal). It is never
 * taken from a client request, so a caller cannot escalate a RESEARCH or CONTROLLED run into an
 * executable one by submitting a flag.
 *
 * <ul>
 *   <li>{@link #RESEARCH} — analysis only. Never produces an order.</li>
 *   <li>{@link #CONTROLLED_PAPER_EVALUATION} — owner-initiated PAPER evaluation without final
 *       certification, isolated and bounded. PAPER engine only; it can never reach broker dispatch.</li>
 *   <li>{@link #AUTOMATED_PAPER} — unattended PAPER execution. Requires an active, unexpired CERTIFIED
 *       decision with paper readiness and READY data.</li>
 *   <li>{@link #LIVE} — real-money dispatch. Requires LIVE permission on top of certification, and the
 *       existing owner approvals, broker authorization and risk controls are still enforced by the
 *       live path itself.</li>
 * </ul>
 */
public enum ExecutionContext {
    RESEARCH,
    CONTROLLED_PAPER_EVALUATION,
    AUTOMATED_PAPER,
    LIVE;

    /** True only for contexts that may produce an order at all. */
    public boolean mayPlaceOrder() {
        return this != RESEARCH;
    }

    /** Only LIVE may ever reach a broker. Every other context is structurally paper-only. */
    public boolean mayDispatchToBroker() {
        return this == LIVE;
    }
}
