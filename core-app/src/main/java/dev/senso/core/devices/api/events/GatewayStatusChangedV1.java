package dev.senso.core.devices.api.events;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.events.Externalized;

/** Смена наблюдаемого состояния шлюза для SSE владельца. */
@Externalized(Exchanges.NOTIFICATIONS + "::" + RoutingKeys.GATEWAY_STATUS)
public record GatewayStatusChangedV1(
        UUID ownerId, UUID gatewayId, String state, Instant lastSeenAt, Instant updatedAt) {}
