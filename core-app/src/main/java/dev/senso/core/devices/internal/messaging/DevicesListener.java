package dev.senso.core.devices.internal.messaging;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.messaging.Headers;
import dev.senso.contracts.messaging.Queues;
import dev.senso.contracts.mqtt.payload.DeviceDiscoveredPayload;
import dev.senso.contracts.mqtt.payload.DeviceInventoryPayload;
import dev.senso.contracts.mqtt.payload.GatewayStatusPayload;
import dev.senso.core.devices.internal.service.DeviceDiscoveryService;
import dev.senso.core.shared.role.WorkerRole;
import dev.senso.kernel.error.ValidationException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Листенер возвращается после коммита сервиса. Исключение уходит в обычный retry/DLQ контейнера. */
@Component
@WorkerRole
class DevicesListener {

    private static final Logger log = LoggerFactory.getLogger(DevicesListener.class);
    private static final Pattern TRACEPARENT = Pattern.compile("^[0-9a-f]{2}-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$");

    private final DeviceDiscoveryService discovery;
    private final ObjectMapper json;

    DevicesListener(DeviceDiscoveryService discovery, ObjectMapper json) {
        this.discovery = discovery;
        this.json = json;
    }

    @RabbitListener(queues = Queues.DEVICES_INBOUND)
    void onMessage(
            ValidatedMessageV1 message, @Header(name = Headers.TRACEPARENT, required = false) String traceparent) {
        var envelope = message.envelope();
        var previousMdc = MDC.getCopyOfContextMap();
        try {
            MDC.put("gatewayId", message.gatewayId());
            MDC.put("messageId", envelope.messageId().toString());
            if (traceparent != null) {
                var trace = TRACEPARENT.matcher(traceparent);
                if (trace.matches()) {
                    MDC.put("traceId", trace.group(1));
                }
            }
            switch (envelope.type()) {
                case DEVICE_DISCOVERED -> {
                    var payload = readPayload(envelope.payload(), DeviceDiscoveredPayload.class);
                    MDC.put("deviceId", payload.deviceId());
                    discovery.discover(message.gatewayId(), envelope.messageId(), envelope.sentAt(), payload);
                }
                case DEVICE_INVENTORY ->
                    discovery.inventory(
                            message.gatewayId(),
                            envelope.messageId(),
                            envelope.sentAt(),
                            readPayload(envelope.payload(), DeviceInventoryPayload.class));
                case GATEWAY_STATUS ->
                    discovery.updateGatewayStatus(
                            message.gatewayId(),
                            envelope.bootId(),
                            envelope.sentAt(),
                            readPayload(envelope.payload(), GatewayStatusPayload.class));
                default -> throw new ValidationException("Unexpected devices message type");
            }
            log.debug("Device registry observation handled, type={}", envelope.type());
        } catch (RuntimeException failure) {
            log.warn(
                    "Device registry observation failed, type={}, error={}",
                    envelope.type(),
                    failure.getClass().getSimpleName());
            throw failure;
        } finally {
            if (previousMdc == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previousMdc);
            }
        }
    }

    private <T> T readPayload(Object value, Class<T> payloadType) {
        T payload = json.convertValue(value, payloadType);
        if (payload == null) {
            throw new ValidationException("Missing devices message payload");
        }
        return payload;
    }
}
