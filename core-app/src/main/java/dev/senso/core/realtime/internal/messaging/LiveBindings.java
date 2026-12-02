package dev.senso.core.realtime.internal.messaging;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.shared.role.ApiRole;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Binding.DestinationType;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/** Создаёт и удаляет привязки device.<uuid> к senso.live. */
@Component
@ApiRole
public class LiveBindings {

    private static final Logger log = LoggerFactory.getLogger(LiveBindings.class);

    private final AmqpAdmin admin;
    private final Queue liveQueue;
    private final Set<UUID> bound = ConcurrentHashMap.newKeySet();

    public LiveBindings(
            AmqpAdmin admin,
            @Qualifier(RealtimeTopology.LIVE_QUEUE_BEAN) Queue liveQueue,
            ConnectionFactory connectionFactory) {
        this.admin = admin;
        this.liveQueue = liveQueue;
        connectionFactory.addConnectionListener(connection -> rebindAll());
    }

    /** Начать получать значения устройства. */
    public void bind(UUID deviceId) {
        admin.declareBinding(binding(deviceId));
        bound.add(deviceId);
        log.debug("Live binding added: deviceId={}", deviceId);
    }

    /** Перестать получать значения устройства. */
    public void unbind(UUID deviceId) {
        bound.remove(deviceId);
        try {
            admin.removeBinding(binding(deviceId));
            log.debug("Live binding removed: deviceId={}", deviceId);
        } catch (RuntimeException e) {
            log.warn("Live binding was not removed: deviceId={} cause={}", deviceId, e.toString());
        }
    }

    Set<UUID> boundDevices() {
        return Set.copyOf(bound);
    }

    private void rebindAll() {
        for (UUID deviceId : Set.copyOf(bound)) {
            try {
                admin.declareBinding(binding(deviceId));
            } catch (RuntimeException e) {
                log.warn("Live binding was not restored: deviceId={} cause={}", deviceId, e.toString());
            }
        }
    }

    private Binding binding(UUID deviceId) {
        return new Binding(
                liveQueue.getName(),
                DestinationType.QUEUE,
                Exchanges.LIVE,
                RoutingKeys.liveDevice(deviceId),
                null);
    }
}
