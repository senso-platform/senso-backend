package dev.senso.core.realtime.internal.messaging;

import dev.senso.core.realtime.internal.LiveValueThrottle;
import dev.senso.core.realtime.internal.RealtimeDispatcher;
import dev.senso.core.shared.role.ApiRole;
import java.time.Clock;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Периодические задачи: heartbeat и отложенные значения. */
@Component
@ApiRole
public class RealtimeMaintenance {

    /** Heartbeat каждые 15 секунд. */
    static final long HEARTBEAT_INTERVAL_MS = 15_000L;

    /** Проверка отложенных значений и сроков. */
    static final long FLUSH_INTERVAL_MS = 250L;

    private final LiveValueThrottle throttle;
    private final RealtimeDispatcher dispatcher;
    private final Clock clock;

    public RealtimeMaintenance(LiveValueThrottle throttle, RealtimeDispatcher dispatcher, Clock clock) {
        this.throttle = throttle;
        this.dispatcher = dispatcher;
        this.clock = clock;
    }

    @Scheduled(fixedRate = HEARTBEAT_INTERVAL_MS, initialDelay = HEARTBEAT_INTERVAL_MS)
    public void heartbeat() {
        dispatcher.heartbeat();
    }

    @Scheduled(fixedDelay = FLUSH_INTERVAL_MS)
    public void flushAndExpire() {
        Instant now = clock.instant();
        throttle.drainDue(now).forEach(dispatcher::sendLiveValue);
        dispatcher.closeExpired(now);
    }
}
