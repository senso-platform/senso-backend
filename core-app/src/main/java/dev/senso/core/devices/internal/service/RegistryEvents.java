package dev.senso.core.devices.internal.service;

import dev.senso.core.devices.api.events.DeviceChangedV1;
import dev.senso.core.devices.api.events.GatewayStatusChangedV1;
import dev.senso.core.devices.internal.domain.Device;
import dev.senso.core.devices.internal.domain.Gateway;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** Публикует изменения в текущей транзакции, чтобы Modulith зарегистрировал их в outbox. */
@Component
class RegistryEvents {

    private final ApplicationEventPublisher publisher;

    RegistryEvents(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    void deviceChanged(UUID ownerId, Device device) {
        publisher.publishEvent(new DeviceChangedV1(
                ownerId,
                device.getGatewayId(),
                device.getId(),
                device.getStatus().name(),
                device.getConnectivity().name(),
                device.getUpdatedAt()));
    }

    void gatewayStatusChanged(Gateway gateway) {
        publisher.publishEvent(new GatewayStatusChangedV1(
                gateway.getOwnerId(),
                gateway.getId(),
                gateway.getState().name(),
                gateway.getLastSeenAt(),
                gateway.getUpdatedAt()));
    }
}
