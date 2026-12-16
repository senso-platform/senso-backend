package dev.senso.core.realtime.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.senso.core.realtime.internal.messaging.LiveBindings;
import dev.senso.kernel.id.Ids;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;

/** Тесты реестра соединений. */
class SseConnectionRegistryTest {

    private final LiveBindings bindings = mock(LiveBindings.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final SseConnectionRegistry registry = new SseConnectionRegistry(bindings, meters);

    private final UUID alice = Ids.newId();
    private final UUID bob = Ids.newId();
    private final UUID device = Ids.newId();

    @Test
    void firstSubscriberCreatesBindingAndLastOneRemovesIt() {
        RecordingConnection first = new RecordingConnection(alice, Set.of(device));
        RecordingConnection second = new RecordingConnection(alice, Set.of(device));

        registry.register(first);
        registry.register(second);
        verify(bindings, times(1)).bind(device);

        registry.unregister(first.id());
        verify(bindings, never()).unbind(device);

        registry.unregister(second.id());
        verify(bindings).unbind(device);
        assertThat(registry.watchedDevices()).isEmpty();
    }

    @Test
    void connectionsOfUserNeverContainOtherUsers() {
        RecordingConnection aliceTab1 = new RecordingConnection(alice, Set.of());
        RecordingConnection aliceTab2 = new RecordingConnection(alice, Set.of());
        RecordingConnection bobTab = new RecordingConnection(bob, Set.of());
        registry.register(aliceTab1);
        registry.register(aliceTab2);
        registry.register(bobTab);

        assertThat(registry.connectionsOfUser(alice)).containsExactlyInAnyOrder(aliceTab1, aliceTab2);
        assertThat(registry.connectionsOfUser(bob)).containsExactly(bobTab);
        assertThat(registry.connectionsOfUser(Ids.newId())).isEmpty();
    }

    @Test
    void connectionsWatchingContainOnlySubscribersOfThatDevice() {
        UUID otherDevice = Ids.newId();
        RecordingConnection watcher = new RecordingConnection(alice, Set.of(device));
        RecordingConnection notWatching = new RecordingConnection(alice, Set.of(otherDevice));
        registry.register(watcher);
        registry.register(notWatching);

        assertThat(registry.connectionsWatching(device)).containsExactly(watcher);
        assertThat(registry.connectionsWatching(Ids.newId())).isEmpty();
    }

    @Test
    void brokerFailureLeavesNoHalfRegisteredConnection() {
        UUID secondDevice = Ids.newId();
        doThrow(new AmqpConnectException(new java.net.ConnectException("broker down")))
                .when(bindings)
                .bind(secondDevice);
        RecordingConnection connection = new RecordingConnection(alice, Set.of(device, secondDevice));

        assertThatThrownBy(() -> registry.register(connection)).isInstanceOf(AmqpConnectException.class);

        assertThat(registry.size()).isZero();
        assertThat(registry.watchedDevices()).isEmpty();
    }

    @Test
    void unregisterIsIdempotent() {
        RecordingConnection connection = new RecordingConnection(alice, Set.of(device));
        registry.register(connection);

        registry.unregister(connection.id());
        registry.unregister(connection.id());
        registry.unregister(Ids.newId());

        verify(bindings, times(1)).unbind(device);
        assertThat(registry.size()).isZero();
    }

    @Test
    void shutdownCompletesExistingAndConcurrentStreams() {
        var existing = new RecordingConnection(alice, Set.of(device));
        var late = new RecordingConnection(bob, Set.of(device));
        registry.register(existing);
        registry.closeAll();
        registry.register(late);
        registry.closeAll();

        assertThat(existing.emitterClosed()).isTrue();
        assertThat(late.emitterClosed()).isTrue();
        assertThat(registry.size()).isZero();
        verify(bindings).bind(device);
        verify(bindings).unbind(device);
    }

    @Test
    void gaugeShowsOpenConnections() {
        registry.register(new RecordingConnection(alice, Set.of()));
        registry.register(new RecordingConnection(bob, Set.of()));

        assertThat(meters.get("sse.connections").gauge().value()).isEqualTo(2.0);
    }
}
