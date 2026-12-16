package dev.senso.core.realtime.internal;

import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.kernel.error.ProblemTypes;
import dev.senso.kernel.error.SensoException;
import dev.senso.kernel.error.ValidationException;
import dev.senso.kernel.id.Ids;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/** Открывает SSE-поток: проверяет лимиты и права на устройства. */
@Service
@ApiRole
public class RealtimeStreamService {

    /** Первое событие после подключения. */
    public static final String READY_EVENT = "stream.ready";

    private static final Logger log = LoggerFactory.getLogger(RealtimeStreamService.class);

    /** Запас ко времени жизни потока. */
    private static final long EMITTER_TIMEOUT_MARGIN_MS = 60_000L;

    private final DeviceQueries devices;
    private final SseConnectionRegistry registry;
    private final RealtimeProperties properties;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public RealtimeStreamService(
            DeviceQueries devices,
            SseConnectionRegistry registry,
            RealtimeProperties properties,
            JsonMapper jsonMapper,
            Clock clock) {
        this.devices = devices;
        this.registry = registry;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    /** Чужое устройство даёт NotFoundException (404). */
    public SseEmitter open(UUID userId, List<UUID> requestedDeviceIds, Instant tokenExpiresAt) {
        Set<UUID> deviceIds = new LinkedHashSet<>();
        requestedDeviceIds.stream().filter(Objects::nonNull).forEach(deviceIds::add);
        if (deviceIds.size() > properties.maxDevicesPerStream()) {
            throw new ValidationException(
                    "deviceIds: no more than " + properties.maxDevicesPerStream() + " devices per stream");
        }
        if (registry.connectionsOfUser(userId).size() >= properties.maxConnectionsPerUser()) {
            throw new SensoException(ProblemTypes.RATE_LIMITED, 429, "Too many open streams");
        }
        for (UUID deviceId : deviceIds) {
            devices.find(userId, deviceId);
        }

        Instant now = clock.instant();
        Instant closesAt = now.plus(properties.maxConnectionDuration());
        if (tokenExpiresAt.isBefore(closesAt)) {
            closesAt = tokenExpiresAt;
        }
        if (!now.isBefore(closesAt)) {
            throw new dev.senso.kernel.error.UnauthorizedException("Access token expired");
        }
        SseEmitter emitter =
                new SseEmitter(java.time.Duration.between(now, closesAt).toMillis() + EMITTER_TIMEOUT_MARGIN_MS);
        SseConnection connection = new SseConnection(Ids.newId(), userId, deviceIds, closesAt, emitter);

        // При обрыве соединение удаляется из реестра.
        emitter.onCompletion(() -> registry.unregister(connection.id()));
        emitter.onTimeout(() -> {
            registry.unregister(connection.id());
            connection.close();
        });
        emitter.onError(error -> registry.unregister(connection.id()));

        registry.register(connection);
        connection.send(READY_EVENT, readyPayload(connection));

        try (var user = MDC.putCloseable("userId", userId.toString())) {
            log.info("SSE stream opened: connectionId={} devices={}", connection.id(), deviceIds.size());
        }
        return emitter;
    }

    private String readyPayload(SseConnection connection) {
        return jsonMapper.writeValueAsString(new StreamReady(
                connection.id(),
                List.copyOf(connection.deviceIds()),
                connection.closesAt().toString()));
    }

    /** Данные события stream.ready. */
    public record StreamReady(UUID connectionId, List<UUID> deviceIds, String closesAt) {}
}
