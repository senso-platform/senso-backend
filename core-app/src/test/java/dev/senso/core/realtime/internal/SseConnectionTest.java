package dev.senso.core.realtime.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.senso.kernel.id.Ids;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Тесты одного соединения. */
class SseConnectionTest {

    @Test
    void eventIdsGrowMonotonically() {
        RecordingConnection connection = new RecordingConnection(Ids.newId(), Set.of());

        connection.send("alert.created", "{}");
        connection.send("alert.updated", "{}");
        connection.send("telemetry", "{}");

        assertThat(connection.sent()).extracting(RecordingConnection.Sent::id).containsExactly(1L, 2L, 3L);
    }

    @Test
    void afterClientIsGoneNothingIsSentAnymore() {
        RecordingConnection connection = new RecordingConnection(Ids.newId(), Set.of());
        connection.send("alert.created", "{}");

        connection.clientGone();

        assertThat(connection.send("alert.updated", "{}")).isFalse();
        assertThat(connection.isClosed()).isTrue();
        assertThat(connection.heartbeat()).isFalse();
        assertThat(connection.sentEvents()).containsExactly("alert.created");
    }

    @Test
    void closeIsIdempotentAndStopsSending() {
        RecordingConnection connection = new RecordingConnection(Ids.newId(), Set.of());

        connection.close();
        connection.close();

        assertThat(connection.emitterClosed()).isTrue();
        assertThat(connection.send("alert.created", "{}")).isFalse();
        assertThat(connection.sent()).isEmpty();
    }
}
