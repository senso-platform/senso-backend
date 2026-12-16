package dev.senso.core.realtime.internal.web;

import dev.senso.core.realtime.internal.RealtimeStreamService;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.openapi.api.RealtimeApi;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@ApiRole
public class RealtimeStreamController implements RealtimeApi {
    private final RealtimeStreamService streams;
    private final CurrentUserId currentUser;

    public RealtimeStreamController(RealtimeStreamService streams, CurrentUserId currentUser) {
        this.streams = streams;
        this.currentUser = currentUser;
    }

    @Override
    public ResponseEntity<SseEmitter> stream(List<UUID> deviceIds) {
        var emitter =
                streams.open(currentUser.get(), deviceIds == null ? List.of() : deviceIds, currentUser.expiresAt());
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }
}
