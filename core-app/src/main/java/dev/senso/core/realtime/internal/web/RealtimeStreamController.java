package dev.senso.core.realtime.internal.web;

import dev.senso.core.realtime.internal.RealtimeStreamService;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.kernel.error.UnauthorizedException;
import dev.senso.kernel.security.CurrentUserId;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** GET /api/v1/stream — SSE-поток пользователя. */
@RestController
@ApiRole
public class RealtimeStreamController {

    /** Префикс /api/v1 добавляет ApiPathConfig. */
    public static final String PATH = "/stream";

    /** Запрещает nginx буферизовать поток. */
    static final String NO_PROXY_BUFFERING = "X-Accel-Buffering";

    private final RealtimeStreamService streams;
    private final ObjectProvider<CurrentUserId> currentUser;

    public RealtimeStreamController(RealtimeStreamService streams, ObjectProvider<CurrentUserId> currentUser) {
        this.streams = streams;
        this.currentUser = currentUser;
    }

    @GetMapping(PATH)
    public ResponseEntity<SseEmitter> stream(@RequestParam(name = "deviceIds", required = false) List<UUID> deviceIds) {
        UUID userId = currentUserId();
        SseEmitter emitter = streams.open(userId, deviceIds == null ? List.of() : deviceIds);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header(NO_PROXY_BUFFERING, "no")
                .body(emitter);
    }

    private UUID currentUserId() {
        CurrentUserId source = currentUser.getIfAvailable();
        if (source == null) {
            throw new UnauthorizedException("Authentication required");
        }
        return source.currentUserId().orElseThrow(() -> new UnauthorizedException("Authentication required"));
    }
}
