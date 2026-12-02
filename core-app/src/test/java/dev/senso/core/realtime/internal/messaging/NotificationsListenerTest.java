package dev.senso.core.realtime.internal.messaging;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.senso.core.realtime.internal.RealtimeDispatcher;
import dev.senso.core.realtime.internal.RecordingConnection;
import dev.senso.core.realtime.internal.SseConnectionRegistry;
import dev.senso.kernel.id.Ids;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Тесты приёма уведомлений. */
class NotificationsListenerTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final SseConnectionRegistry registry = new SseConnectionRegistry(mock(LiveBindings.class), meters);
    private final NotificationsListener listener = new NotificationsListener(
            new RealtimeDispatcher(registry, meters), JsonMapper.builder().build(), meters);

    private final UUID owner = Ids.newId();
    private final UUID stranger = Ids.newId();

    @Test
    void notificationReachesOwnerOnlyWithBodyAsCompactJson() {
        RecordingConnection ownerTab = register(owner);
        RecordingConnection strangerTab = register(stranger);
        String body = """
                {
                  "ownerId": "%s",
                  "alertId": "0195f3c2-7d1e-7a4b-9c11-2b6f0e5a8d34",
                  "message": "line1\\nline2"
                }
                """.formatted(owner);

        listener.onNotification(message("alert.created", body));

        assertThat(ownerTab.sent()).singleElement().satisfies(sent -> {
            assertThat(sent.event()).isEqualTo("alert.created");
            assertThat(sent.data()).doesNotContain("\n").contains("0195f3c2-7d1e-7a4b-9c11-2b6f0e5a8d34");
        });
        assertThat(strangerTab.sent()).isEmpty();
    }

    @Test
    void notificationWithoutOwnerIsDropped() {
        RecordingConnection ownerTab = register(owner);

        listener.onNotification(message("alert.created", "{\"alertId\":\"x\"}"));

        assertThat(ownerTab.sent()).isEmpty();
        assertThat(dropped("no-owner")).isEqualTo(1.0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "[1,2,3]", "\"text\"", ""})
    void malformedBodyIsDroppedWithoutException(String body) {
        RecordingConnection ownerTab = register(owner);

        listener.onNotification(message("alert.created", body));

        assertThat(ownerTab.sent()).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"Alert.Created", "alert created", "alert.created\nevent:x", "telemetry", "stream.ready"})
    void eventNamesThatBreakSseOrImpersonateRealtimeAreDropped(String event) {
        RecordingConnection ownerTab = register(owner);

        listener.onNotification(message(event, "{\"ownerId\":\"" + owner + "\"}"));

        assertThat(ownerTab.sent()).isEmpty();
        assertThat(dropped("event-name")).isEqualTo(1.0);
    }

    @Test
    void ownerWithoutOpenStreamsIsNotAnError() {
        listener.onNotification(message("alert.created", "{\"ownerId\":\"" + owner + "\"}"));

        assertThat(registry.size()).isZero();
    }

    private RecordingConnection register(UUID userId) {
        RecordingConnection connection = new RecordingConnection(userId, Set.of());
        registry.register(connection);
        return connection;
    }

    private double dropped(String reason) {
        return meters.get(NotificationsListener.DROPPED_METRIC)
                .tag("source", "notifications")
                .tag("reason", reason)
                .counter()
                .count();
    }

    private static Message message(String routingKey, String body) {
        Message message = MessageBuilder.withBody(body.getBytes(UTF_8)).build();
        message.getMessageProperties().setReceivedRoutingKey(routingKey);
        return message;
    }
}
