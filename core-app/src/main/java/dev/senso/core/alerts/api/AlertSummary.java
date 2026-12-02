package dev.senso.core.alerts.api;

/**
 * Counters for the alert badge and the summary endpoint. {@code open} and {@code acknowledged} are still
 * actionable; severity counters include both of those states.
 */
public record AlertSummary(
        long open,
        long acknowledged,
        long resolved,
        long criticalUnresolved,
        long warningUnresolved,
        long infoUnresolved) {

    public long unresolved() {
        return open + acknowledged;
    }
}
