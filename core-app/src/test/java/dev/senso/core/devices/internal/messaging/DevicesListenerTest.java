package dev.senso.core.devices.internal.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.mqtt.Envelope;
import dev.senso.contracts.mqtt.MessageType;
import dev.senso.contracts.mqtt.payload.DeviceDiscoveredPayload;
import dev.senso.contracts.mqtt.payload.DeviceInventoryPayload;
import dev.senso.contracts.mqtt.payload.GatewayStatusPayload;
import dev.senso.core.devices.internal.service.DeviceDiscoveryService;
import dev.senso.kernel.error.ConflictException;
import dev.senso.kernel.error.ValidationException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import tools.jackson.databind.json.JsonMapper;

class DevicesListenerTest {

    private static final UUID MESSAGE = UUID.fromString("0195f3b8-0a2b-7c3d-9e4f-a1b2c3d4e5ff");
    private static final String GATEWAY = "gw-test";
    private static final String BOOT = "boot-current";
    private static final Instant SENT = Instant.parse("2026-12-16T08:30:00Z");

    private final DeviceDiscoveryService discovery = mock(DeviceDiscoveryService.class);
    private final DevicesListener listener =
            new DevicesListener(discovery, JsonMapper.builder().build());

    @Test
    void dispatchesValidatedInventoryAndLastWillWithoutRewritingTimestamps() {
        listener.onMessage(validated(MessageType.DEVICE_INVENTORY, Map.of("devices", java.util.List.of())), null);
        listener.onMessage(validated(MessageType.GATEWAY_STATUS, Map.of("state", "OFFLINE")), null);

        verify(discovery).inventory(GATEWAY, MESSAGE, SENT, new DeviceInventoryPayload(java.util.List.of()));
        verify(discovery)
                .updateGatewayStatus(GATEWAY, BOOT, SENT, new GatewayStatusPayload("OFFLINE", null, null, null, null));
    }

    @Test
    void serviceFailureEscapesForRetryAndMdcIsRestored() {
        var payload = new DeviceDiscoveredPayload("sensor-1", "TEMPERATURE", null, null);
        String traceId = "8c25dbd9879f4724ae5e3edaa77dff8f";
        var failure = new ConflictException("Gateway pending device limit reached");
        doAnswer(invocation -> {
                    assertThat(MDC.get("gatewayId")).isEqualTo(GATEWAY);
                    assertThat(MDC.get("messageId")).isEqualTo(MESSAGE.toString());
                    assertThat(MDC.get("deviceId")).isEqualTo("sensor-1");
                    assertThat(MDC.get("traceId")).isEqualTo(traceId);
                    throw failure;
                })
                .when(discovery)
                .discover(eq(GATEWAY), eq(MESSAGE), eq(SENT), eq(payload));

        try (var trace = MDC.putCloseable("traceId", "previous-trace")) {
            assertThatThrownBy(() -> listener.onMessage(
                            validated(
                                    MessageType.DEVICE_DISCOVERED,
                                    Map.of("deviceId", "sensor-1", "deviceType", "TEMPERATURE")),
                            "00-" + traceId + "-0011223344556677-01"))
                    .isSameAs(failure);
            assertThat(MDC.get("traceId")).isEqualTo("previous-trace");
            assertThat(MDC.get("messageId")).isNull();
            assertThat(MDC.get("gatewayId")).isNull();
            assertThat(MDC.get("deviceId")).isNull();
        }
    }

    @Test
    void rejectsOtherRoutingTypesAndMissingPayload() {
        assertThatThrownBy(() -> listener.onMessage(validated(MessageType.TELEMETRY, Map.of()), null))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> listener.onMessage(validated(MessageType.DEVICE_DISCOVERED, null), null))
                .isInstanceOf(ValidationException.class);
        verifyNoInteractions(discovery);
    }

    private static ValidatedMessageV1 validated(MessageType type, Object payload) {
        var envelope = new Envelope(1, MESSAGE, GATEWAY, type, SENT, BOOT, null, payload, null);
        return new ValidatedMessageV1(envelope, SENT.plusSeconds(10), GATEWAY, false);
    }
}
