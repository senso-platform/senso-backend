package dev.senso.core.realtime.internal;

import dev.senso.core.shared.role.ApiRole;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Collection;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Отправляет события в открытые соединения и убирает мёртвые. */
@Component
@ApiRole
public class RealtimeDispatcher {

    /** Имя SSE-события для живых значений. */
    public static final String TELEMETRY_EVENT = "telemetry";

    private static final Logger log = LoggerFactory.getLogger(RealtimeDispatcher.class);

    private final SseConnectionRegistry registry;
    private final MeterRegistry meterRegistry;

    public RealtimeDispatcher(SseConnectionRegistry registry, MeterRegistry meterRegistry) {
        this.registry = registry;
        this.meterRegistry = meterRegistry;
    }

    /** Событие только для соединений владельца. */
    public int sendToOwner(UUID ownerId, String event, String data) {
        return deliver(registry.connectionsOfUser(ownerId), event, data);
    }

    /** Значение только для подписчиков устройства. */
    public int sendLiveValue(UUID deviceId, String data) {
        return deliver(registry.connectionsWatching(deviceId), TELEMETRY_EVENT, data);
    }

    /** Heartbeat всем соединениям. */
    public void heartbeat() {
        for (SseConnection connection : registry.all()) {
            if (!connection.heartbeat()) {
                registry.unregister(connection.id());
            }
        }
    }

    /** Закрывает потоки с истёкшим сроком. */
    public void closeExpired(Instant now) {
        for (SseConnection connection : registry.all()) {
            if (!now.isBefore(connection.closesAt())) {
                log.debug("SSE connection expired: connectionId={}", connection.id());
                connection.close();
                registry.unregister(connection.id());
            }
        }
    }

    private int deliver(Collection<SseConnection> targets, String event, String data) {
        int delivered = 0;
        for (SseConnection connection : targets) {
            if (connection.send(event, data)) {
                delivered++;
            } else {
                registry.unregister(connection.id());
            }
        }
        if (delivered > 0) {
            Counter.builder("sse.events.sent")
                    .description("События, отправленные клиентам по SSE")
                    .tag("event", event)
                    .register(meterRegistry)
                    .increment(delivered);
        }
        return delivered;
    }
}
