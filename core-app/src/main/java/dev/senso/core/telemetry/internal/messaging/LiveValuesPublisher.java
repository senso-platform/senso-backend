package dev.senso.core.telemetry.internal.messaging;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.Headers;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.shared.role.WorkerRole;
import dev.senso.core.telemetry.internal.persistence.Measurement;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Доставляет последний сохранённый сэмпл каждого устройства из пакета после коммита. */
@Component
@WorkerRole
public class LiveValuesPublisher {

    private static final Logger log = LoggerFactory.getLogger(LiveValuesPublisher.class);

    private final RabbitTemplate rabbit;
    private final Counter failures;

    public LiveValuesPublisher(RabbitTemplate rabbit, MeterRegistry meters) {
        this.rabbit = rabbit;
        this.failures = Counter.builder("telemetry.live.publish.failures")
                .description("Ошибки отправки живой телеметрии после коммита")
                .register(meters);
    }

    public void publishAfterCommit(String gatewayId, UUID messageId, String traceparent, List<Measurement> inserted) {
        if (inserted.isEmpty()) {
            return;
        }
        Map<UUID, Instant> latest = new HashMap<>();
        for (Measurement row : inserted) {
            latest.merge(row.deviceId(), row.ts(), (a, b) -> a.isAfter(b) ? a : b);
        }
        Map<UUID, Map<String, Double>> metrics = new HashMap<>();
        for (Measurement row : inserted) {
            if (row.ts().equals(latest.get(row.deviceId()))) {
                metrics.computeIfAbsent(row.deviceId(), id -> new HashMap<>()).put(row.metric(), row.value());
            }
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                metrics.forEach((id, values) -> publish(
                        new LiveValue(id, latest.get(id).toString(), values), gatewayId, messageId, traceparent));
            }
        });
    }

    private void publish(LiveValue value, String gatewayId, UUID messageId, String traceparent) {
        try {
            rabbit.convertAndSend(Exchanges.LIVE, RoutingKeys.liveDevice(value.deviceId()), value, message -> {
                var props = message.getMessageProperties();
                props.setDeliveryMode(MessageDeliveryMode.NON_PERSISTENT);
                props.setHeader(Headers.X_GATEWAY_ID, gatewayId);
                props.setHeader(Headers.X_MESSAGE_ID, messageId.toString());
                if (traceparent != null) {
                    props.setHeader(Headers.TRACEPARENT, traceparent);
                }
                return message;
            });
        } catch (RuntimeException e) {
            failures.increment();
            log.warn("Live telemetry publishing failed: deviceId={}", value.deviceId(), e);
        }
    }

    record LiveValue(UUID deviceId, String ts, Map<String, Double> metrics) {}
}
