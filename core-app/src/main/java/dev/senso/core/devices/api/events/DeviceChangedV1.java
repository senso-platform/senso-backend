package dev.senso.core.devices.api.events;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.events.Externalized;

/** Изменение карточки устройства для SSE владельца. */
@Externalized(Exchanges.NOTIFICATIONS + "::" + RoutingKeys.DEVICE_UPDATED)
public record DeviceChangedV1(
        UUID ownerId, UUID gatewayId, UUID deviceId, String status, String connectivity, Instant updatedAt) {}
