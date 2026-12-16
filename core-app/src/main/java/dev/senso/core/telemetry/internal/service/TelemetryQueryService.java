package dev.senso.core.telemetry.internal.service;

import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.telemetry.internal.domain.MeasurementPoint;
import dev.senso.core.telemetry.internal.domain.MeasurementResolution;
import dev.senso.core.telemetry.internal.persistence.Measurement;
import dev.senso.core.telemetry.internal.persistence.MeasurementReader;
import dev.senso.kernel.error.ValidationException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Чтение телеметрии устройства, доступного владельцу. */
@Service
@ApiRole
public class TelemetryQueryService {

    static final int MAX_RAW_POINTS = 10_000;
    private final DeviceQueries devices;
    private final MeasurementReader measurements;

    public TelemetryQueryService(DeviceQueries devices, MeasurementReader measurements) {
        this.devices = devices;
        this.measurements = measurements;
    }

    @Transactional(readOnly = true)
    public List<Measurement> latest(UUID ownerId, UUID deviceId) {
        devices.find(ownerId, deviceId);
        return measurements.latest(deviceId);
    }

    @Transactional(readOnly = true)
    public History history(UUID ownerId, UUID deviceId, String metric, Instant from, Instant to, String resolution) {
        devices.find(ownerId, deviceId);
        if (from == null || to == null || !from.isBefore(to)) {
            throw new ValidationException("from must be before to");
        }
        if (metric == null || metric.isEmpty() || metric.length() > 64 || metric.indexOf(0) >= 0) {
            throw new ValidationException("Invalid metric name");
        }
        Duration range = Duration.between(from, to);
        MeasurementResolution selected = MeasurementResolution.parse(resolution);
        if (selected == MeasurementResolution.RAW) {
            if (selected.covers(range)) {
                var raw = measurements.raw(deviceId, metric, from, to, MAX_RAW_POINTS + 1);
                if (raw.size() <= MAX_RAW_POINTS) {
                    return new History(selected, raw);
                }
            }
            selected = MeasurementResolution.MINUTE.covers(range)
                    ? MeasurementResolution.MINUTE
                    : MeasurementResolution.HOUR;
        }
        if (!selected.covers(range)) {
            throw new ValidationException("Time range is too large for resolution " + selected.token());
        }
        return new History(selected, measurements.aggregated(deviceId, metric, from, to, selected));
    }

    public record History(MeasurementResolution resolution, List<MeasurementPoint> points) {}
}
