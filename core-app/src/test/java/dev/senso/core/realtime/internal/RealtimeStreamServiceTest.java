package dev.senso.core.realtime.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.realtime.internal.messaging.LiveBindings;
import dev.senso.core.support.OwnershipTestSupport;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.SensoException;
import dev.senso.kernel.error.ValidationException;
import dev.senso.kernel.id.Ids;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Тесты открытия потока и проверки прав. */
class RealtimeStreamServiceTest {

    private static final UUID OWNER = OwnershipTestSupport.OWNER;
    private static final UUID STRANGER = OwnershipTestSupport.STRANGER;
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    private final DeviceQueries devices = mock(DeviceQueries.class);
    private final LiveBindings bindings = mock(LiveBindings.class);
    private final SseConnectionRegistry registry = new SseConnectionRegistry(bindings, new SimpleMeterRegistry());
    private final RealtimeStreamService service = new RealtimeStreamService(
            devices,
            registry,
            new RealtimeProperties(3, Duration.ofSeconds(1), Duration.ofMinutes(15), 2),
            JsonMapper.builder().build(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    private final UUID ownDevice = Ids.newId();

    @Test
    void streamWithOwnDeviceIsRegisteredAndSubscribed() {
        service.open(OWNER, List.of(ownDevice, ownDevice));

        assertThat(registry.connectionsOfUser(OWNER)).singleElement().satisfies(connection -> {
            assertThat(connection.deviceIds()).containsExactly(ownDevice);
            assertThat(connection.closesAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        });
        verify(devices).find(OWNER, ownDevice);
        verify(bindings).bind(ownDevice);
    }

    @Test
    void foreignDeviceLooksMissingAndNoStreamIsOpened() {
        when(devices.find(STRANGER, ownDevice)).thenThrow(new NotFoundException("Device not found"));

        OwnershipTestSupport.assertHiddenFromStranger(() -> service.open(STRANGER, List.of(ownDevice)));

        assertThat(registry.size()).isZero();
        verify(bindings, never()).bind(any());
    }

    @Test
    void oneForeignDeviceAmongOwnOnesRejectsTheWholeStream() {
        UUID foreign = Ids.newId();
        when(devices.find(OWNER, foreign)).thenThrow(new NotFoundException("Device not found"));

        assertThatThrownBy(() -> service.open(OWNER, List.of(ownDevice, foreign)))
                .isInstanceOf(NotFoundException.class);

        assertThat(registry.size()).isZero();
        verify(bindings, never()).bind(any());
    }

    @Test
    void tooManyDevicesIsValidationErrorBeforeAnyLookup() {
        List<UUID> four = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            four.add(Ids.newId());
        }

        assertThatThrownBy(() -> service.open(OWNER, four)).isInstanceOf(ValidationException.class);

        verify(devices, never()).find(any(), any());
    }

    @Test
    void streamWithoutDevicesNeedsNoBinding() {
        service.open(OWNER, List.of());

        assertThat(registry.connectionsOfUser(OWNER)).singleElement().satisfies(connection -> assertThat(
                        connection.deviceIds())
                .isEmpty());
        verify(bindings, never()).bind(any());
    }

    @Test
    void connectionLimitPerUserIs429AndDoesNotAffectOtherUsers() {
        service.open(OWNER, List.of());
        service.open(OWNER, List.of());

        assertThatThrownBy(() -> service.open(OWNER, List.of()))
                .isInstanceOfSatisfying(SensoException.class, e -> assertThat(e.getStatus())
                        .isEqualTo(429));
        service.open(STRANGER, List.of());

        assertThat(registry.connectionsOfUser(OWNER)).hasSize(2);
        assertThat(registry.connectionsOfUser(STRANGER)).hasSize(1);
    }
}
