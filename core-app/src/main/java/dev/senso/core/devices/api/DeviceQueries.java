package dev.senso.core.devices.api;

import dev.senso.kernel.page.CursorPage;
import dev.senso.kernel.page.PageRequestParams;
import java.util.Optional;
import java.util.UUID;

/** Public module API. Owner ids must come from a trusted authentication context. */
public interface DeviceQueries {

    /** Worker lookup: only approved, ACTIVE devices can accept telemetry. */
    Optional<DeviceView> resolve(String gatewayExternalId, String deviceExternalId);

    /**
     * Worker lookup regardless of status: alerts from the gateway IDS are recorded even for a device that is
     * PENDING, DISABLED or REJECTED. Ownership still comes from the gateway.
     */
    Optional<DeviceView> resolveAnyStatus(String gatewayExternalId, String deviceExternalId);

    /** Worker lookup of a gateway by its external MQTT id; includes the owner used to scope alerts. */
    Optional<GatewayView> resolveGateway(String gatewayExternalId);

    /** A foreign device is indistinguishable from a missing device (404). */
    DeviceView find(UUID ownerId, UUID deviceId);

    /** gatewayId is optional; a supplied foreign gateway produces 404. */
    CursorPage<DeviceView> list(UUID ownerId, UUID gatewayId, PageRequestParams params);
}
