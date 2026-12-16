package dev.senso.core.devices.internal.service;

import dev.senso.core.devices.api.Connectivity;
import dev.senso.core.devices.api.DeviceStatus;
import java.util.UUID;

public record DeviceFilters(UUID gatewayId, DeviceStatus status, Connectivity connectivity, String type, String query) {

    String searchPrefix() {
        if (query == null) {
            return null;
        }
        return query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }
}
