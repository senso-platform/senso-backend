package dev.senso.core.alerts.internal.messaging;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.messaging.Queues;
import dev.senso.contracts.mqtt.MessageType;
import dev.senso.contracts.mqtt.payload.SecurityEventPayload;
import dev.senso.core.alerts.internal.service.AlertIngestService;
import dev.senso.core.shared.role.WorkerRole;
import dev.senso.kernel.error.ValidationException;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Consumes schema-validated {@code security.event.v1}. Acknowledgment is automatic after the method returns, i.e.
 * after the ingest transaction commits; an exception triggers the configured retries and finally
 * {@code q.dlq.failed}. The database deduplication makes those retries safe.
 */
@Component
@WorkerRole
class AlertsListener {

    private final AlertIngestService ingestService;
    private final ObjectMapper objectMapper;

    AlertsListener(AlertIngestService ingestService, ObjectMapper objectMapper) {
        this.ingestService = ingestService;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = Queues.ALERTS_INBOUND)
    void onMessage(ValidatedMessageV1 message) {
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
            MDC.remove("gatewayId");
            MDC.remove("messageId");
            MDC.remove("deviceId");
        }
    }
}
