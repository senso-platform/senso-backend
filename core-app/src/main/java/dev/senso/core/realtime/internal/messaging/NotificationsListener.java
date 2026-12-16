package dev.senso.core.realtime.internal.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dev.senso.core.realtime.internal.RealtimeDispatcher;
import dev.senso.core.realtime.internal.RealtimeStreamService;
import dev.senso.core.shared.role.ApiRole;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Принимает уведомления из senso.notifications и отправляет владельцу. */
@Component
@ApiRole
public class NotificationsListener {

    static final String DROPPED_METRIC = "realtime.messages.dropped";

    /** Допустимое имя события. */
    private static final Pattern EVENT_NAME = Pattern.compile("^[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)*$");

    private static final int MAX_EVENT_NAME_LENGTH = 64;

    private static final Logger log = LoggerFactory.getLogger(NotificationsListener.class);

    private final RealtimeDispatcher dispatcher;
    private final JsonMapper jsonMapper;
    private final MeterRegistry meterRegistry;

    public NotificationsListener(RealtimeDispatcher dispatcher, JsonMapper jsonMapper, MeterRegistry meterRegistry) {
        this.dispatcher = dispatcher;
        this.jsonMapper = jsonMapper;
        this.meterRegistry = meterRegistry;
    }

    @RabbitListener(
            messageConverter = RealtimeTopology.RAW_CONVERTER,
            queues = "#{" + RealtimeTopology.NOTIFICATIONS_QUEUE_BEAN + ".name}")
    public void onNotification(Message message) {
        String event = message.getMessageProperties().getReceivedRoutingKey();
        if (!isAllowedEventName(event)) {
            drop("event-name", event);
            return;
        }
        JsonNode body;
        OwnerAddress address;
        try {
            body = jsonMapper.readTree(message.getBody());
            if (body == null || !body.isObject()) {
                drop("not-object", event);
                return;
            }
            address = jsonMapper.treeToValue(body, OwnerAddress.class);
        } catch (RuntimeException e) {
            drop("malformed", event);
            return;
        }
        if (address.ownerId() == null) {
            drop("no-owner", event);
            return;
        }
        int delivered = dispatcher.sendToOwner(address.ownerId(), event, jsonMapper.writeValueAsString(body));
        log.debug("Notification dispatched: event={} ownerId={} connections={}", event, address.ownerId(), delivered);
    }

    static boolean isAllowedEventName(String event) {
        return event != null
                && event.length() <= MAX_EVENT_NAME_LENGTH
                && EVENT_NAME.matcher(event).matches()
                // Эти имена отправляет только сам realtime.
                && !event.equals(RealtimeDispatcher.TELEMETRY_EVENT)
                && !event.equals(RealtimeStreamService.READY_EVENT)
                && !event.startsWith("stream.");
    }

    private void drop(String reason, String event) {
        log.warn("Notification dropped: reason={} event={}", reason, event);
        Counter.builder(DROPPED_METRIC)
                .description("Сообщения брокера, которые realtime отбросил")
                .tag("source", "notifications")
                .tag("reason", reason)
                .register(meterRegistry)
                .increment();
    }

    /** Читаем из тела только ownerId. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OwnerAddress(UUID ownerId) {}
}
