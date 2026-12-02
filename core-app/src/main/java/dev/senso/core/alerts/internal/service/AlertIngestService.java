package dev.senso.core.alerts.internal.service;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.mqtt.MessageType;
import dev.senso.contracts.mqtt.payload.SecurityEventPayload;
import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.core.alerts.api.events.AlertRaisedV1;
import dev.senso.core.alerts.internal.domain.AlertFingerprint;
import dev.senso.core.alerts.internal.persistence.AlertHistoryStore;
import dev.senso.core.alerts.internal.persistence.AlertHistoryStore.HistoryAction;
import dev.senso.core.alerts.internal.persistence.AlertIngestStore;
import dev.senso.core.alerts.internal.persistence.AlertIngestStore.AlertWrite;
import dev.senso.core.alerts.internal.persistence.AlertIngestStore.UpsertResult;
import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.devices.api.DeviceView;
import dev.senso.core.devices.api.GatewayView;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.ValidationException;
import dev.senso.kernel.id.Ids;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Accepts one {@code SECURITY_EVENT} from {@code senso.validated}. The sequence is deliberate:
 *
 * <ol>
 *   <li>resolve the gateway (owner is denormalized from {@code devices::api});
 *   <li>validate the payload, so an invalid message is not remembered as processed;
 *   <li>reserve {@code (gateway_id, message_id)} — redelivery is a no-op;
 *   <li>upsert by fingerprint in one statement, so concurrent deliveries cannot open two rows.
 * </ol>
 *
 * <p>One message is one transaction; the listener acknowledges only after commit (AGENTS.md §6).
 */
@Service
public class AlertIngestService {

    static final String INGEST = "alerts.ingest";

    /**
     * Micrometer/Prometheus reserves the {@code _created} suffix for counter creation timestamps, so
     * {@code alerts.created} would be exported as {@code alerts_total}. {@code alerts.raised} maps to the intended
     * {@code alerts_raised_total}.
     */
    static final String CREATED = "alerts.raised";

    private static final Logger log = LoggerFactory.getLogger(AlertIngestService.class);
    private static final Pattern CODE = Pattern.compile("^[A-Z0-9_]{3,64}$");
    private static final int MAX_MESSAGE_LENGTH = 2000;

    private final DeviceQueries devices;
    private final AlertIngestStore ingestStore;
    private final AlertHistoryStore history;
    private final ApplicationEventPublisher events;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final MeterRegistry meters;
    private final Counter createdCounter;
    private final Counter updatedCounter;
    private final Counter duplicateCounter;

    public AlertIngestService(
            DeviceQueries devices,
            AlertIngestStore ingestStore,
            AlertHistoryStore history,
            ApplicationEventPublisher events,
            JsonMapper jsonMapper,
            Clock clock,
            MeterRegistry meters) {
        this.devices = devices;
        this.ingestStore = ingestStore;
        this.history = history;
        this.events = events;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.meters = meters;
        this.createdCounter = counter(meters, "created");
        this.updatedCounter = counter(meters, "updated");
        this.duplicateCounter = counter(meters, "duplicate");
    }

    @Transactional
    public IngestResult accept(ValidatedMessageV1 message, SecurityEventPayload payload) {
        if (message.envelope().type() != MessageType.SECURITY_EVENT) {
            throw new ValidationException("Only SECURITY_EVENT messages are accepted by the alerts module");
        }
        if (message.envelope().messageId() == null) {
            throw new ValidationException("Security event has no message id");
        }
        if (payload == null) {
            throw new ValidationException("Security event has no payload");
        }
        GatewayView gateway = devices.resolveGateway(message.gatewayId())
                .orElseThrow(() -> new NotFoundException("Gateway not found"));

        AlertSeverity severity = severity(payload.severity());
        String code = code(payload.code());
        String text = messageText(payload.message());
        Instant occurredAt = occurredAt(payload, message);
        Instant now = clock.instant();

        if (!ingestStore.markProcessed(gateway.id(), message.envelope().messageId(), now)) {
            duplicateCounter.increment();
            return new IngestResult(null, Outcome.DUPLICATE, 0);
        }

        UUID deviceId = payload.deviceId() == null
                ? null
                : devices.resolveAnyStatus(message.gatewayId(), payload.deviceId())
                        .map(DeviceView::id)
                        .orElse(null);
        Map<String, Object> details = details(payload);
        String fingerprint = AlertFingerprint.of(gateway.externalId(), payload.deviceId(), code);
        UUID alertId = Ids.newId();

        UpsertResult result = ingestStore.upsert(
                new AlertWrite(
                        alertId,
                        gateway.ownerId(),
                        gateway.id(),
                        deviceId,
                        AlertSource.GATEWAY_IDS,
                        severity,
                        code,
                        text,
                        fingerprint,
                        occurredAt,
                        now),
                jsonMapper.writeValueAsString(details));

        if (result.inserted()) {
            createdCounter.increment();
            Counter.builder(CREATED)
                    .description("Alerts opened by the gateway IDS")
                    .tag("severity", severity.name())
                    .tag("source", AlertSource.GATEWAY_IDS.name())
                    .register(meters)
                    .increment();
            history.append(
                    result.id(), null, HistoryAction.RAISED, Map.of("code", code, "severity", severity.name()), now);
            events.publishEvent(new AlertRaisedV1(
                    result.id(),
                    gateway.ownerId(),
                    gateway.id(),
                    deviceId,
                    AlertSource.GATEWAY_IDS.name(),
                    severity.name(),
                    code,
                    text,
                    AlertStatus.OPEN.name(),
                    result.occurrences(),
                    occurredAt,
                    result.firstOccurredAt(),
                    result.lastOccurredAt()));
        } else {
            updatedCounter.increment();
        }

        try (var gatewayMdc = MDC.putCloseable("gatewayId", gateway.externalId());
                var messageMdc = MDC.putCloseable(
                        "messageId", message.envelope().messageId().toString());
                var userMdc = MDC.putCloseable("userId", gateway.ownerId().toString())) {
            if (deviceId != null) {
                MDC.put("deviceId", deviceId.toString());
            }
            log.info(
                    "Security alert {}: id={} severity={} code={} occurrences={}",
                    result.inserted() ? "opened" : "extended",
                    result.id(),
                    severity,
                    code,
                    result.occurrences());
        } finally {
            MDC.remove("deviceId");
        }

        return new IngestResult(
                result.id(), result.inserted() ? Outcome.CREATED : Outcome.UPDATED, result.occurrences());
    }

    private Instant occurredAt(SecurityEventPayload payload, ValidatedMessageV1 message) {
        if (payload.detectedAt() != null) {
            return payload.detectedAt();
        }
        return message.receivedAt() != null ? message.receivedAt() : clock.instant();
    }

    private static AlertSeverity severity(String value) {
        if (value == null) {
            throw new ValidationException("Security event has no severity");
        }
        try {
            return AlertSeverity.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Unsupported alert severity", e);
        }
    }

    private static String code(String value) {
        if (value == null || !CODE.matcher(value).matches()) {
            throw new ValidationException("Alert code must match " + CODE.pattern());
        }
        return value;
    }

    private static String messageText(String value) {
        if (value == null || value.isBlank() || value.length() > MAX_MESSAGE_LENGTH) {
            throw new ValidationException(
                    "Alert message must contain between 1 and " + MAX_MESSAGE_LENGTH + " characters");
        }
        return value;
    }

    private static Map<String, Object> details(SecurityEventPayload payload) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (payload.details() != null) {
            details.putAll(payload.details());
        }
        if (payload.detector() != null) {
            Map<String, Object> detector = new LinkedHashMap<>();
            detector.put("name", payload.detector().name());
            if (payload.detector().version() != null) {
                detector.put("version", payload.detector().version());
            }
            // Gateway details win on key collision: they are the evidence, detector is metadata.
            details.putIfAbsent("detector", detector);
        }
        return details;
    }

    private static Counter counter(MeterRegistry meters, String result) {
        return Counter.builder(INGEST)
                .description("Security events processed by the alerts module")
                .tag("result", result)
                .register(meters);
    }

    public enum Outcome {
        CREATED,
        UPDATED,
        DUPLICATE
    }

    /**
     * @param alertId id of the opened/extended alert; {@code null} for a duplicate delivery
     */
    public record IngestResult(UUID alertId, Outcome outcome, int occurrences) {}
}
