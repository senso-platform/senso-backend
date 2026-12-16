package dev.senso.core.alerts.internal.messaging;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.messaging.Headers;
import dev.senso.contracts.messaging.Queues;
import dev.senso.contracts.mqtt.MessageType;
import dev.senso.contracts.mqtt.payload.SecurityEventPayload;
import dev.senso.core.alerts.internal.service.AlertIngestService;
import dev.senso.core.shared.role.WorkerRole;
import dev.senso.kernel.error.ValidationException;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Принимает проверенные события IDS. Контейнер подтверждает сообщение после коммита.
 * При ошибке он повторяет попытки и затем отправляет сообщение в DLQ.
 */
@Component
@WorkerRole
class AlertsListener {

    private static final Pattern TRACEPARENT = Pattern.compile("^[0-9a-f]{2}-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$");
    private final AlertIngestService ingestService;
    private final ObjectMapper objectMapper;

    AlertsListener(AlertIngestService ingestService, ObjectMapper objectMapper) {
        this.ingestService = ingestService;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = Queues.ALERTS_INBOUND)
    void onMessage(
            ValidatedMessageV1 message, @Header(name = Headers.TRACEPARENT, required = false) String traceparent) {
        var previous = MDC.getCopyOfContextMap();
        if (traceparent != null) {
            var match = TRACEPARENT.matcher(traceparent);
            if (match.matches()) {
                MDC.put("traceId", match.group(1));
            }
        }
        MDC.put("gatewayId", message.gatewayId());
        MDC.put("messageId", String.valueOf(message.envelope().messageId()));
        try {
            if (message.envelope().type() != MessageType.SECURITY_EVENT) {
                throw new ValidationException("Unexpected message type on q.alerts.inbound");
            }
            SecurityEventPayload payload =
                    objectMapper.convertValue(message.envelope().payload(), SecurityEventPayload.class);
            if (payload == null) {
                throw new ValidationException("Security event has no payload");
            }
            if (payload.deviceId() != null) {
                MDC.put("deviceId", payload.deviceId());
            }
            ingestService.accept(message, payload);
        } finally {
            if (previous == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previous);
            }
        }
    }
}
