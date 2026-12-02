package dev.senso.core.alerts.api.events;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.events.Externalized;

/**
 * A new alert was opened. Published inside the ingest transaction, so the Spring Modulith outbox guarantees that
 * the alert row and the notification are not lost independently. The realtime API instance fans it out as SSE
 * {@code alert.created} to the owner.
 *
 * <p>Payload fields are primitives, UUID, Instant and String only (AGENTS.md §3.6).
 */
@Externalized(Exchanges.NOTIFICATIONS + "::" + RoutingKeys.ALERT_CREATED)
public record AlertRaisedV1(
        UUID alertId,
        UUID ownerId,
        UUID gatewayId,
        UUID deviceId,
        String source,
        String severity,
        String code,
        String message,
        String status,
        int occurrences,
        Instant occurredAt,
        Instant firstOccurredAt,
        Instant lastOccurredAt) {}
