package dev.senso.core.alerts.api;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Alert as seen by other modules (and, later, by the REST adapter). {@code details} is gateway-supplied JSON:
 * it is stored and returned as data, never interpreted.
 */
public record AlertView(
        UUID id,
        UUID ownerId,
        UUID gatewayId,
        UUID deviceId,
        AlertSource source,
        AlertSeverity severity,
        String code,
        String message,
        Map<String, Object> details,
        AlertStatus status,
        int occurrences,
        Instant firstOccurredAt,
        Instant lastOccurredAt,
        UUID acknowledgedBy,
        Instant acknowledgedAt,
        UUID resolvedBy,
        Instant resolvedAt,
        Instant createdAt) {

    public AlertView {
        details = immutableObject(details);
    }

    private static Map<String, Object> immutableObject(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source != null) {
            source.forEach((key, value) -> copy.put(key, immutableValue(value)));
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Object immutableValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put((String) key, immutableValue(item)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            list.forEach(item -> copy.add(immutableValue(item)));
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
