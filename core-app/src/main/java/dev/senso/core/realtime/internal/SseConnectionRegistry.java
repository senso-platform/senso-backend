package dev.senso.core.realtime.internal;

import dev.senso.core.realtime.internal.messaging.LiveBindings;
import dev.senso.core.shared.role.ApiRole;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Все открытые соединения этого инстанса (только в памяти). */
@Component
@ApiRole
public class SseConnectionRegistry {

    private static final Logger log = LoggerFactory.getLogger(SseConnectionRegistry.class);

    private final Map<UUID, SseConnection> connections = new ConcurrentHashMap<>();
    /** Устройство → подписанные соединения. */
    private final Map<UUID, Set<UUID>> deviceSubscribers = new ConcurrentHashMap<>();

    private final LiveBindings liveBindings;
    private final Object lock = new Object();
    private boolean stopping;

    public SseConnectionRegistry(LiveBindings liveBindings, MeterRegistry meterRegistry) {
        this.liveBindings = liveBindings;
        Gauge.builder("sse.connections", connections, Map::size)
                .description("Открытые SSE-соединения на инстансе")
                .register(meterRegistry);
    }

    /** Добавляет соединение и привязки для новых устройств. */
    public void register(SseConnection connection) {
        synchronized (lock) {
            if (stopping) {
                connection.close();
                return;
            }
            List<UUID> newlyBound = new ArrayList<>();
            try {
                for (UUID deviceId : connection.deviceIds()) {
                    if (subscribersOf(deviceId).isEmpty()) {
                        liveBindings.bind(deviceId);
                        newlyBound.add(deviceId);
                    }
                }
            } catch (RuntimeException e) {
                newlyBound.forEach(liveBindings::unbind);
                throw e;
            }
            for (UUID deviceId : connection.deviceIds()) {
                deviceSubscribers
                        .computeIfAbsent(deviceId, key -> ConcurrentHashMap.newKeySet())
                        .add(connection.id());
            }
            connections.put(connection.id(), connection);
        }
        log.debug(
                "SSE connection registered: connectionId={} userId={} devices={}",
                connection.id(),
                connection.userId(),
                connection.deviceIds().size());
    }

    /** Удаляет соединение, повторный вызов безопасен. */
    public void unregister(UUID connectionId) {
        SseConnection removed;
        synchronized (lock) {
            removed = connections.remove(connectionId);
            if (removed == null) {
                return;
            }
            for (UUID deviceId : removed.deviceIds()) {
                Set<UUID> subscribers = deviceSubscribers.get(deviceId);
                if (subscribers == null) {
                    continue;
                }
                subscribers.remove(connectionId);
                if (subscribers.isEmpty()) {
                    deviceSubscribers.remove(deviceId);
                    liveBindings.unbind(deviceId);
                }
            }
        }
        log.debug("SSE connection unregistered: connectionId={} userId={}", connectionId, removed.userId());
    }

    /** Соединения пользователя. */
    public List<SseConnection> connectionsOfUser(UUID userId) {
        return connections.values().stream()
                .filter(connection -> connection.userId().equals(userId))
                .toList();
    }

    /** Соединения, подписанные на устройство. */
    public List<SseConnection> connectionsWatching(UUID deviceId) {
        return subscribersOf(deviceId).stream()
                .map(connections::get)
                .filter(connection -> connection != null)
                .toList();
    }

    public Optional<SseConnection> find(UUID connectionId) {
        return Optional.ofNullable(connections.get(connectionId));
    }

    public Collection<SseConnection> all() {
        return List.copyOf(connections.values());
    }

    public int size() {
        return connections.size();
    }

    /** Устройства, на которые есть подписчики. */
    public Set<UUID> watchedDevices() {
        return Set.copyOf(deviceSubscribers.keySet());
    }

    /** Завершаем потоки до ожидания активных HTTP-запросов Tomcat. */
    @EventListener(ContextClosedEvent.class)
    void closeAll() {
        synchronized (lock) {
            stopping = true;
        }
        for (SseConnection connection : all()) {
            connection.close();
            unregister(connection.id());
        }
    }

    private Set<UUID> subscribersOf(UUID deviceId) {
        Set<UUID> subscribers = deviceSubscribers.get(deviceId);
        return subscribers == null ? Set.of() : subscribers;
    }
}
