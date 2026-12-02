package dev.senso.core.realtime.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.senso.kernel.id.Ids;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Тесты ограничения частоты. */
class LiveValueThrottleTest {

    private static final Instant T0 = Instant.parse("2026-12-02T10:00:00Z");

    private final LiveValueThrottle throttle =
            new LiveValueThrottle(new RealtimeProperties(20, Duration.ofSeconds(1), Duration.ofMinutes(15), 5));

    private final UUID device = Ids.newId();

    @Test
    void firstValueGoesImmediately() {
        assertThat(throttle.offer(device, "v1", T0)).contains("v1");
    }

    @Test
    void earlyValuesAreCoalescedToTheLatestAndSentWhenIntervalPasses() {
        throttle.offer(device, "v1", T0);

        assertThat(throttle.offer(device, "v2", T0.plusMillis(200))).isEmpty();
        assertThat(throttle.offer(device, "v3", T0.plusMillis(400))).isEmpty();
        assertThat(throttle.drainDue(T0.plusMillis(900))).isEmpty();

        assertThat(throttle.drainDue(T0.plusMillis(1000))).containsExactly(Map.entry(device, "v3"));
        assertThat(throttle.drainDue(T0.plusMillis(1100))).isEmpty();
    }

    @Test
    void afterFlushTheIntervalStartsAgain() {
        throttle.offer(device, "v1", T0);
        throttle.offer(device, "v2", T0.plusMillis(500));
        throttle.drainDue(T0.plusMillis(1000));

        assertThat(throttle.offer(device, "v3", T0.plusMillis(1500))).isEmpty();
        assertThat(throttle.offer(device, "v4", T0.plusMillis(2000))).contains("v4");
    }

    @Test
    void devicesAreThrottledIndependently() {
        UUID other = Ids.newId();
        throttle.offer(device, "a1", T0);

        assertThat(throttle.offer(other, "b1", T0.plusMillis(10))).contains("b1");
    }

    @Test
    void idleDevicesAreForgotten() {
        throttle.offer(device, "v1", T0);

        throttle.drainDue(T0.plusSeconds(5));

        assertThat(throttle.trackedDevices()).isZero();
    }
}
