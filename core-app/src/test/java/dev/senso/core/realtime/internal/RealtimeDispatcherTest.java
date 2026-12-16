package dev.senso.core.realtime.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.senso.core.realtime.internal.messaging.LiveBindings;
import dev.senso.kernel.id.Ids;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Тесты отправки событий. */
class RealtimeDispatcherTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final SseConnectionRegistry registry = new SseConnectionRegistry(mock(LiveBindings.class), meters);
    private final RealtimeDispatcher dispatcher = new RealtimeDispatcher(registry, meters);

    private final UUID alice = Ids.newId();
    private final UUID bob = Ids.newId();

    @Test
    void ownerEventReachesAllOwnerTabsAndNobodyElse() {
        RecordingConnection aliceTab1 = register(new RecordingConnection(alice, Set.of()));
        RecordingConnection aliceTab2 = register(new RecordingConnection(alice, Set.of()));
        RecordingConnection bobTab = register(new RecordingConnection(bob, Set.of()));

        int delivered = dispatcher.sendToOwner(alice, "alert.created", "{\"ownerId\":\"" + alice + "\"}");

        assertThat(delivered).isEqualTo(2);
        assertThat(aliceTab1.sentEvents()).containsExactly("alert.created");
        assertThat(aliceTab2.sentEvents()).containsExactly("alert.created");
        assertThat(bobTab.sent()).isEmpty();
        assertThat(meters.get("sse.events.sent")
                        .tag("event", "alert.created")
                        .counter()
                        .count())
                .isEqualTo(2.0);
    }

    @Test
    void liveValueReachesOnlySubscribersOfTheDevice() {
        UUID device = Ids.newId();
        RecordingConnection subscriber = register(new RecordingConnection(alice, Set.of(device)));
        RecordingConnection sameOwnerOtherPage = register(new RecordingConnection(alice, Set.of()));

        dispatcher.sendLiveValue(device, "{\"deviceId\":\"" + device + "\"}");

        assertThat(subscriber.sentEvents()).containsExactly(RealtimeDispatcher.TELEMETRY_EVENT);
        assertThat(sameOwnerOtherPage.sent()).isEmpty();
    }

    @Test
    void noSubscribersIsNotAnError() {
        assertThat(dispatcher.sendToOwner(alice, "alert.created", "{}")).isZero();
        assertThat(dispatcher.sendLiveValue(Ids.newId(), "{}")).isZero();
    }

    @Test
    void goneClientIsRemovedOnFirstFailedSend() {
        RecordingConnection gone = register(new RecordingConnection(alice, Set.of()));
        RecordingConnection alive = register(new RecordingConnection(alice, Set.of()));
        gone.clientGone();

        int delivered = dispatcher.sendToOwner(alice, "alert.created", "{}");

        assertThat(delivered).isEqualTo(1);
        assertThat(registry.all()).containsExactly(alive);
    }

    @Test
    void heartbeatKeepsAliveClientsAndRemovesGoneOnes() {
        RecordingConnection alive = register(new RecordingConnection(alice, Set.of()));
        RecordingConnection gone = register(new RecordingConnection(bob, Set.of()));
        gone.clientGone();

        dispatcher.heartbeat();

        assertThat(alive.heartbeats()).isEqualTo(1);
        assertThat(registry.all()).containsExactly(alive);
    }

    @Test
    void expiredStreamsAreClosedByServer() {
        Instant now = Instant.parse("2026-12-02T10:15:00Z");
        RecordingConnection expired = register(new RecordingConnection(alice, Set.of(), now));
        RecordingConnection valid = register(new RecordingConnection(alice, Set.of(), now.plusSeconds(1)));

        dispatcher.closeExpired(now);

        assertThat(expired.emitterClosed()).isTrue();
        assertThat(valid.emitterClosed()).isFalse();
        assertThat(registry.all()).containsExactly(valid);
    }

    private RecordingConnection register(RecordingConnection connection) {
        registry.register(connection);
        return connection;
    }
}
