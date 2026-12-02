package dev.senso.core.realtime.internal;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Одно открытое SSE-соединение пользователя. */
public class SseConnection {

    private final UUID id;
    private final UUID userId;
    private final Set<UUID> deviceIds;
    private final Instant closesAt;
    private final SseEmitter emitter;

    private long lastEventId;
    private boolean closed;

    public SseConnection(UUID id, UUID userId, Set<UUID> deviceIds, Instant closesAt, SseEmitter emitter) {
        this.id = id;
        this.userId = userId;
        this.deviceIds = Set.copyOf(deviceIds);
        this.closesAt = closesAt;
        this.emitter = emitter;
    }

    public UUID id() {
        return id;
    }

    public UUID userId() {
        return userId;
    }

    /** Устройства, на которые подписано соединение. */
    public Set<UUID> deviceIds() {
        return deviceIds;
    }

    public Instant closesAt() {
        return closesAt;
    }

    public SseEmitter emitter() {
        return emitter;
    }

    /** Вернёт false, если клиент уже отключился. */
    public synchronized boolean send(String event, String data) {
        if (closed) {
            return false;
        }
        try {
            write(lastEventId + 1, event, data);
            lastEventId++;
            return true;
        } catch (IOException | IllegalStateException e) {
            // Клиент отключился.
            closed = true;
            return false;
        }
    }

    /** Heartbeat, чтобы соединение не закрылось. */
    public synchronized boolean heartbeat() {
        if (closed) {
            return false;
        }
        try {
            writeHeartbeat();
            return true;
        } catch (IOException | IllegalStateException e) {
            closed = true;
            return false;
        }
    }

    /** Закрывает поток со стороны сервера. */
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            closeEmitter();
        } catch (IllegalStateException e) {
            // Уже закрыт.
        }
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    protected void write(long eventId, String event, String data) throws IOException {
        emitter.send(SseEmitter.event().id(Long.toString(eventId)).name(event).data(data));
    }

    protected void writeHeartbeat() throws IOException {
        emitter.send(SseEmitter.event().comment("heartbeat"));
    }

    protected void closeEmitter() {
        emitter.complete();
    }
}
