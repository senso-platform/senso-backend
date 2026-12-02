package dev.senso.core.alerts.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.mqtt.Envelope;
import dev.senso.contracts.mqtt.MessageType;
import dev.senso.contracts.mqtt.payload.SecurityEventPayload;
import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import dev.senso.core.alerts.api.events.AlertRaisedV1;
import dev.senso.core.alerts.internal.persistence.AlertHistoryStore;
import dev.senso.core.alerts.internal.persistence.AlertHistoryStore.HistoryAction;
import dev.senso.core.alerts.internal.persistence.AlertIngestStore;
import dev.senso.core.alerts.internal.persistence.AlertIngestStore.AlertWrite;
import dev.senso.core.alerts.internal.persistence.AlertIngestStore.UpsertResult;
import dev.senso.core.devices.api.Connectivity;
import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.devices.api.DeviceStatus;
import dev.senso.core.devices.api.DeviceView;
import dev.senso.core.devices.api.GatewayState;
import dev.senso.core.devices.api.GatewayView;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.ValidationException;
import dev.senso.kernel.id.Ids;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.json.JsonMapper;

class AlertIngestServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-03T09:00:00Z");
    private static final Instant DETECTED = Instant.parse("2026-12-03T08:59:59Z");
    private static final UUID OWNER = Ids.newId();
    private static final UUID GATEWAY = Ids.newId();
    private static final UUID DEVICE = Ids.newId();

    private final DeviceQueries devices = mock(DeviceQueries.class);
    private final AlertIngestStore store = mock(AlertIngestStore.class);
    private final AlertHistoryStore history = mock(AlertHistoryStore.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private AlertIngestService service;

    @BeforeEach
    void setUp() {
        service = new AlertIngestService(
                devices,
                store,
                history,
                events,
                jsonMapper,
                Clock.fixed(NOW, ZoneOffset.UTC),
                new SimpleMeterRegistry());
        when(devices.resolveGateway("gw-lab"))
                .thenReturn(Optional.of(
                        new GatewayView(GATEWAY, OWNER, "gw-lab", "Lab", GatewayState.ONLINE, NOW, "1.0", NOW)));
        when(devices.resolveAnyStatus("gw-lab", "sensor-1"))
                .thenReturn(Optional.of(new DeviceView(
                        DEVICE,
                        GATEWAY,
                        "sensor-1",
                        "Fridge",
                        "TEMPERATURE",
                        DeviceStatus.ACTIVE,
                        List.of(),
                        Map.of(),
                        Connectivity.ONLINE,
                        NOW,
                        OWNER,
                        NOW,
                        NOW)));
    }

    @Test
    void firstEventOpensAlertAndPublishesOutboxEvent() {
        UUID messageId = Ids.newId();
        SecurityEventPayload payload = payload();
        UUID alertId = Ids.newId();
        when(store.markProcessed(GATEWAY, messageId, NOW)).thenReturn(true);
        when(store.upsert(any(), anyString())).thenReturn(new UpsertResult(alertId, true, 1, DETECTED, DETECTED));

        var result = service.accept(message(messageId, payload), payload);

        assertThat(result.outcome()).isEqualTo(AlertIngestService.Outcome.CREATED);
        assertThat(result.alertId()).isEqualTo(alertId);
        ArgumentCaptor<AlertWrite> write = ArgumentCaptor.forClass(AlertWrite.class);
        ArgumentCaptor<String> details = ArgumentCaptor.forClass(String.class);
        verify(store).upsert(write.capture(), details.capture());
        assertThat(write.getValue().ownerId()).isEqualTo(OWNER);
        assertThat(write.getValue().gatewayId()).isEqualTo(GATEWAY);
        assertThat(write.getValue().deviceId()).isEqualTo(DEVICE);
        assertThat(write.getValue().source()).isEqualTo(AlertSource.GATEWAY_IDS);
        assertThat(write.getValue().severity()).isEqualTo(AlertSeverity.CRITICAL);
        assertThat(write.getValue().code()).isEqualTo("PHYSICAL_ANOMALY");
        assertThat(write.getValue().fingerprint()).hasSize(64);
        assertThat(details.getValue())
                .contains("temperature", "detector", "ids")
                .contains("0.3.1");
        verify(history).append(eq(alertId), isNull(), eq(HistoryAction.RAISED), any(), eq(NOW));
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue()).isInstanceOf(AlertRaisedV1.class);
        AlertRaisedV1 raised = (AlertRaisedV1) event.getValue();
        assertThat(raised.ownerId()).isEqualTo(OWNER);
        assertThat(raised.deviceId()).isEqualTo(DEVICE);
        assertThat(raised.severity()).isEqualTo("CRITICAL");
        assertThat(raised.occurrences()).isEqualTo(1);
    }

    @Test
    void redeliveredMessageIdIsIgnoredBeforeUpsert() {
        UUID messageId = Ids.newId();
        when(store.markProcessed(GATEWAY, messageId, NOW)).thenReturn(false);

        var result = service.accept(message(messageId, payload()), payload());

        assertThat(result.outcome()).isEqualTo(AlertIngestService.Outcome.DUPLICATE);
        verify(store, never()).upsert(any(), anyString());
        verify(history, never()).append(any(), any(), any(), any(), any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void newMessageWithSameFingerprintExtendsWithoutOutboxEvent() {
        UUID messageId = Ids.newId();
        when(store.markProcessed(GATEWAY, messageId, NOW)).thenReturn(true);
        when(store.upsert(any(), anyString()))
                .thenReturn(new UpsertResult(Ids.newId(), false, 2, DETECTED, DETECTED.plusSeconds(10)));

        var result = service.accept(message(messageId, payload()), payload());

        assertThat(result.outcome()).isEqualTo(AlertIngestService.Outcome.UPDATED);
        assertThat(result.occurrences()).isEqualTo(2);
        verify(events, never()).publishEvent(any());
        verify(history, never()).append(any(), any(), any(), any(), any());
    }

    @Test
    void invalidPayloadIsNotRememberedAsProcessed() {
        UUID messageId = Ids.newId();
        SecurityEventPayload invalid =
                new SecurityEventPayload("sensor-1", "BROKEN", "PHYSICAL_ANOMALY", "message", DETECTED, null, Map.of());

        assertThatThrownBy(() -> service.accept(message(messageId, invalid), invalid))
                .isInstanceOf(ValidationException.class);
        verify(store, never()).markProcessed(any(), any(), any());
        verify(store, never()).upsert(any(), anyString());
    }

    @Test
    void unknownGatewayFailsSoTheMessageIsRetriedThenDeadLettered() {
        UUID messageId = Ids.newId();
        when(devices.resolveGateway("gw-lab")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.accept(message(messageId, payload()), payload()))
                .isInstanceOf(NotFoundException.class);
        verify(store, never()).markProcessed(any(), any(), any());
    }

    @Test
    void gatewayLevelEventHasNoDevice() {
        SecurityEventPayload payload = new SecurityEventPayload(
                null, "WARNING", "SIGNATURE_INVALID", "signature invalid", DETECTED, null, null);
        UUID messageId = Ids.newId();
        when(store.markProcessed(GATEWAY, messageId, NOW)).thenReturn(true);
        when(store.upsert(any(), anyString())).thenReturn(new UpsertResult(Ids.newId(), true, 1, DETECTED, DETECTED));

        service.accept(message(messageId, payload), payload);

        ArgumentCaptor<AlertWrite> write = ArgumentCaptor.forClass(AlertWrite.class);
        verify(store).upsert(write.capture(), anyString());
        assertThat(write.getValue().deviceId()).isNull();
        assertThat(write.getValue().code()).isEqualTo("SIGNATURE_INVALID");
    }

    private static ValidatedMessageV1 message(UUID messageId, SecurityEventPayload payload) {
        Envelope envelope =
                new Envelope(1, messageId, "gw-lab", MessageType.SECURITY_EVENT, NOW, "boot-1", 1L, payload, null);
        return new ValidatedMessageV1(envelope, NOW, "gw-lab", false);
    }

    private static SecurityEventPayload payload() {
        return new SecurityEventPayload(
                "sensor-1",
                "CRITICAL",
                "PHYSICAL_ANOMALY",
                "Температура -500.0 °C вне физически допустимого диапазона",
                DETECTED,
                new SecurityEventPayload.Detector("ids", "0.3.1"),
                Map.of("metric", "temperature", "value", -500.0));
    }
}
