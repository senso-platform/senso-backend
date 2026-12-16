package dev.senso.core.realtime.internal;

import dev.senso.core.shared.role.ApiRole;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Пропускает не больше одного значения в секунду на устройство, остальные заменяет последним. */
@Component
@ApiRole
public class LiveValueThrottle {

    private final Duration minInterval;
    private final Map<UUID, State> states = new HashMap<>();

    public LiveValueThrottle(RealtimeProperties properties) {
        this.minInterval = properties.liveMinInterval();
    }

    /** Вернёт значение, если его можно отправить сейчас, иначе отложит. */
    public synchronized Optional<String> offer(UUID deviceId, String payload, Instant now) {
        State state = states.computeIfAbsent(deviceId, key -> new State());
        if (state.lastSentAt == null || !now.isBefore(state.lastSentAt.plus(minInterval))) {
            state.lastSentAt = now;
            state.pending = null;
            return Optional.of(payload);
        }
        state.pending = payload;
        return Optional.empty();
    }

    /** Отдаёт отложенные значения, которым пора уйти. */
    public synchronized Map<UUID, String> drainDue(Instant now) {
        Map<UUID, String> due = new LinkedHashMap<>();
        Iterator<Map.Entry<UUID, State>> iterator = states.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, State> entry = iterator.next();
            State state = entry.getValue();
            boolean intervalPassed = !now.isBefore(state.lastSentAt.plus(minInterval));
            if (!intervalPassed) {
                continue;
            }
            if (state.pending != null) {
                due.put(entry.getKey(), state.pending);
                state.pending = null;
                state.lastSentAt = now;
            } else {
                iterator.remove();
            }
        }
        return due;
    }

    synchronized int trackedDevices() {
        return states.size();
    }

    private static final class State {
        private Instant lastSentAt;
        private String pending;
    }
}
