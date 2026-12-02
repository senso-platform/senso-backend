package dev.senso.core.alerts.api.events;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.events.Externalized;

/**
 * An alert changed its lifecycle status (acknowledged or resolved). The realtime API instance fans it out as SSE
 * {@code alert.updated} to the owner.
 */
@Externalized(Exchanges.NOTIFICATIONS + "::" + RoutingKeys.ALERT_UPDATED)
public record AlertStateChangedV1(
        UUID alertId,
        UUID ownerId,
        UUID gatewayId,
        UUID deviceId,
        String severity,
        String code,
        String status,
        String previousStatus,
        Instant occurredAt) {}
