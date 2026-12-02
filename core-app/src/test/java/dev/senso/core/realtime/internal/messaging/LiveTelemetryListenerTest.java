package dev.senso.core.realtime.internal.messaging;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.realtime.internal.LiveValueThrottle;
import dev.senso.core.realtime.internal.RealtimeDispatcher;
import dev.senso.core.realtime.internal.RealtimeProperties;
import dev.senso.core.realtime.internal.RecordingConnection;
import dev.senso.core.realtime.internal.SseConnectionRegistry;
import dev.senso.kernel.id.Ids;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Тесты приёма живых значений. */
class LiveTelemetryListenerTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final SseConnectionRegistry registry = new SseConnectionRegistry(mock(LiveBindings.class), meters);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC);
    private final LiveTelemetryListener listener = new LiveTelemetryListener(
            new LiveValueThrottle(new RealtimeProperties(20, Duration.ofSeconds(1), Duration.ofMinutes(15), 5)),
            new RealtimeDispatcher(registry, meters),
            JsonMapper.builder().build(),
            meters,
            clock);

    private final UUID device = Ids.newId();

    @Test
    void valueReachesOnlySubscribersOfTheDevice() {
        RecordingConnection subscriber = register(Ids.newId(), device);
        RecordingConnection otherDeviceSubscriber = register(Ids.newId(), Ids.newId());

        listener.onLiveValue(liveValue(device, device, 4.2));

        assertThat(subscriber.sent()).singleElement().satisfies(sent -> {
            assertThat(sent.event()).isEqualTo("telemetry");
            assertThat(sent.data()).contains("4.2").contains(device.toString());
        });
        assertThat(otherDeviceSubscriber.sent()).isEmpty();
    }

    @Test
    void bodyForAnotherDeviceIsNeverShownUnderThisDevice() {
        RecordingConnection subscriber = register(Ids.newId(), device);

        listener.onLiveValue(liveValue(device, Ids.newId(), 99.0));

        assertThat(subscriber.sent()).isEmpty();
        assertThat(dropped("device-mismatch")).isEqualTo(1.0);
    }

    @Test
    void secondValueWithinIntervalIsHeldBackByThrottle() {
        RecordingConnection subscriber = register(Ids.newId(), device);

        listener.onLiveValue(liveValue(device, device, 1.0));
        listener.onLiveValue(liveValue(device, device, 2.0));

        assertThat(subscriber.sent()).hasSize(1);
    }

    @Test
    void unexpectedRoutingKeyIsDropped() {
        RecordingConnection subscriber = register(Ids.newId(), device);
        Message message = liveValue(device, device, 1.0);
        message.getMessageProperties().setReceivedRoutingKey("device.not-a-uuid");

        listener.onLiveValue(message);

        assertThat(subscriber.sent()).isEmpty();
        assertThat(dropped("routing-key")).isEqualTo(1.0);
    }

    @Test
    void deviceIdIsTakenFromRoutingKey() {
        assertThat(LiveTelemetryListener.deviceIdFrom(RoutingKeys.liveDevice(device)))
                .isEqualTo(device);
        assertThat(LiveTelemetryListener.deviceIdFrom("telemetry.v1")).isNull();
        assertThat(LiveTelemetryListener.deviceIdFrom(null)).isNull();
    }

    private RecordingConnection register(UUID userId, UUID watchedDevice) {
        RecordingConnection connection = new RecordingConnection(userId, Set.of(watchedDevice));
        registry.register(connection);
        return connection;
    }

    private double dropped(String reason) {
        return meters.get(NotificationsListener.DROPPED_METRIC)
                .tag("source", "live")
                .tag("reason", reason)
                .counter()
                .count();
    }

    private static Message liveValue(UUID keyDevice, UUID bodyDevice, double temperature) {
        String body = "{\"deviceId\":\"%s\",\"ts\":\"2026-12-02T09:59:59Z\",\"metrics\":{\"temperature\":%s}}"
                .formatted(bodyDevice, temperature);
        Message message = MessageBuilder.withBody(body.getBytes(UTF_8)).build();
        message.getMessageProperties().setReceivedRoutingKey(RoutingKeys.liveDevice(keyDevice));
        return message;
    }
}
