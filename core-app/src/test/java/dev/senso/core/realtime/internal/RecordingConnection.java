package dev.senso.core.realtime.internal;

import dev.senso.kernel.id.Ids;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Тестовое соединение: запоминает отправленные события. */
public class RecordingConnection extends SseConnection {

    public record Sent(long id, String event, String data) {}

    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private volatile boolean clientGone;
    private volatile int heartbeats;
    private volatile boolean emitterClosed;

    public RecordingConnection(UUID userId, Set<UUID> deviceIds, Instant closesAt) {
        super(Ids.newId(), userId, deviceIds, closesAt, new SseEmitter());
    }

    public RecordingConnection(UUID userId, Set<UUID> deviceIds) {
        this(userId, deviceIds, Instant.parse("2100-01-01T00:00:00Z"));
    }

    public List<Sent> sent() {
        return List.copyOf(sent);
    }

    public List<String> sentEvents() {
        return sent.stream().map(Sent::event).toList();
    }

    public void clientGone() {
        clientGone = true;
    }

    public int heartbeats() {
        return heartbeats;
    }

    public boolean emitterClosed() {
        return emitterClosed;
    }

    @Override
    protected void write(long eventId, String event, String data) throws IOException {
        if (clientGone) {
            throw new IOException("Broken pipe");
        }
        sent.add(new Sent(eventId, event, data));
    }

    @Override
    protected void writeHeartbeat() throws IOException {
        if (clientGone) {
            throw new IOException("Broken pipe");
        }
        heartbeats++;
    }

    @Override
    protected void closeEmitter() {
        emitterClosed = true;
    }
}
