package dev.senso.core.telemetry.internal.web;

import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.core.telemetry.internal.domain.MeasurementPoint;
import dev.senso.core.telemetry.internal.persistence.Measurement;
import dev.senso.core.telemetry.internal.service.TelemetryQueryService;
import dev.senso.openapi.api.TelemetryApi;
import dev.senso.openapi.model.MeasurementDto;
import dev.senso.openapi.model.TelemetryHistoryDto;
import dev.senso.openapi.model.TelemetryPointDto;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ApiRole
class TelemetryController implements TelemetryApi {

    private final CurrentUserId currentUser;
    private final TelemetryQueryService queryService;

    TelemetryController(CurrentUserId currentUser, TelemetryQueryService queryService) {
        this.currentUser = currentUser;
        this.queryService = queryService;
    }

    @Override
    public ResponseEntity<List<MeasurementDto>> getLatestMeasurements(UUID id) {
        return ResponseEntity.ok(queryService.latest(currentUser.get(), id).stream()
                .map(TelemetryController::measurementDto)
                .toList());
    }

    @Override
    public ResponseEntity<TelemetryHistoryDto> getMeasurements(
            UUID id, String metric, OffsetDateTime from, OffsetDateTime to, String resolution) {
        var history = queryService.history(currentUser.get(), id, metric, from.toInstant(), to.toInstant(), resolution);
        return ResponseEntity.ok(new TelemetryHistoryDto()
                .resolution(history.resolution().token())
                .points(history.points().stream()
                        .map(TelemetryController::pointDto)
                        .toList()));
    }

    private static MeasurementDto measurementDto(Measurement measurement) {
        return new MeasurementDto()
                .deviceId(measurement.deviceId())
                .metric(measurement.metric())
                .value(measurement.value())
                .ts(measurement.ts().atOffset(ZoneOffset.UTC));
    }

    private static TelemetryPointDto pointDto(MeasurementPoint point) {
        return new TelemetryPointDto()
                .ts(point.ts().atOffset(ZoneOffset.UTC))
                .value(point.value())
                .min(point.min())
                .max(point.max())
                .samples(point.samples());
    }
}
