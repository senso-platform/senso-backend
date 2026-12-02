package dev.senso.core.alerts.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Filters for the alert journal. All fields are optional; {@code from}/{@code to} apply to
 * {@code lastOccurredAt} and are inclusive.
 */
public record AlertFilter(
        UUID deviceId,
        UUID gatewayId,
        AlertSeverity severity,
        AlertStatus status,
        AlertSource source,
        Instant from,
        Instant to) {

    public static AlertFilter empty() {
        return new AlertFilter(null, null, null, null, null, null, null);
    }
}
