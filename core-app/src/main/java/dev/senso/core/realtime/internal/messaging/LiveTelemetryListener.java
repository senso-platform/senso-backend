package dev.senso.core.realtime.internal.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.realtime.internal.LiveValueThrottle;
import dev.senso.core.realtime.internal.RealtimeDispatcher;
import dev.senso.core.shared.role.ApiRole;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Принимает живые значения из senso.live и отправляет подписчикам. */
@Component
@ApiRole
public class LiveTelemetryListener {

    private static final Logger log = LoggerFactory.getLogger(LiveTelemetryListener.class);

    private final LiveValueThrottle throttle;
    private final RealtimeDispatcher dispatcher;
    private final JsonMapper jsonMapper;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    public LiveTelemetryListener(
            LiveValueThrottle throttle,
            RealtimeDispatcher dispatcher,
            JsonMapper jsonMapper,
            MeterRegistry meterRegistry,
            Clock clock) {
        this.throttle = throttle;
        this.dispatcher = dispatcher;
        this.jsonMapper = jsonMapper;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
    }

    @RabbitListener(
            messageConverter = RealtimeTopology.RAW_CONVERTER,
            queues = "#{" + RealtimeTopology.LIVE_QUEUE_BEAN + ".name}")
    public void onLiveValue(Message message) {
        String routingKey = message.getMessageProperties().getReceivedRoutingKey();
        UUID deviceId = deviceIdFrom(routingKey);
        if (deviceId == null) {
            drop("routing-key", routingKey);
            return;
        }
        JsonNode body;
        DeviceAddress address;
        try {
            body = jsonMapper.readTree(message.getBody());
            if (body == null || !body.isObject()) {
                drop("not-object", routingKey);
                return;
            }
            address = jsonMapper.treeToValue(body, DeviceAddress.class);
        } catch (RuntimeException e) {
            drop("malformed", routingKey);
            return;
        }
        if (!deviceId.equals(address.deviceId())) {
            drop("device-mismatch", routingKey);
            return;
        }
        throttle.offer(deviceId, jsonMapper.writeValueAsString(body), clock.instant())
                .ifPresent(data -> dispatcher.sendLiveValue(deviceId, data));
    }

    static UUID deviceIdFrom(String routingKey) {
        if (routingKey == null || !routingKey.startsWith(RoutingKeys.LIVE_DEVICE_PREFIX)) {
            return null;
        }
        try {
            return UUID.fromString(routingKey.substring(RoutingKeys.LIVE_DEVICE_PREFIX.length()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void drop(String reason, String routingKey) {
        log.warn("Live value dropped: reason={} routingKey={}", reason, routingKey);
        Counter.builder(NotificationsListener.DROPPED_METRIC)
                .description("Сообщения брокера, которые realtime отбросил")
                .tag("source", "live")
                .tag("reason", reason)
                .register(meterRegistry)
                .increment();
    }

    /** Читаем из тела только deviceId. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DeviceAddress(UUID deviceId) {}
}
