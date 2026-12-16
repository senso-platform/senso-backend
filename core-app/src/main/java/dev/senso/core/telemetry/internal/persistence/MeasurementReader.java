package dev.senso.core.telemetry.internal.persistence;

import dev.senso.core.telemetry.internal.domain.MeasurementPoint;
import dev.senso.core.telemetry.internal.domain.MeasurementResolution;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MeasurementReader {

    private static final String LATEST = """
            SELECT DISTINCT ON (metric) ts, device_id, metric, value
            FROM telemetry.measurements
            WHERE device_id = ?
            ORDER BY metric, ts DESC
            """;

    private static final String RAW = """
            SELECT ts, value
            FROM telemetry.measurements
            WHERE device_id = ? AND metric = ? AND ts >= ? AND ts < ?
            ORDER BY ts
            LIMIT ?
            """;

    private static final String AGGREGATED = """
            SELECT bucket, avg_value, min_value, max_value, samples
            FROM %s
            WHERE device_id = ? AND metric = ? AND bucket >= ? AND bucket < ?
            ORDER BY bucket
            """;

    private final JdbcTemplate jdbc;

    public MeasurementReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Measurement> latest(UUID deviceId) {
        return jdbc.query(
                LATEST,
                (rs, rowNum) -> new Measurement(
                        rs.getObject("ts", OffsetDateTime.class).toInstant(),
                        rs.getObject("device_id", UUID.class),
                        rs.getString("metric"),
                        rs.getDouble("value")),
                deviceId);
    }

    public List<MeasurementPoint> raw(UUID deviceId, String metric, Instant from, Instant to, int limit) {
        return jdbc.query(
                RAW,
                (rs, rowNum) -> new MeasurementPoint(
                        rs.getObject("ts", OffsetDateTime.class).toInstant(), rs.getDouble("value"), null, null, null),
                deviceId,
                metric,
                queryBound(from),
                queryBound(to),
                limit);
    }

    public List<MeasurementPoint> aggregated(
            UUID deviceId, String metric, Instant from, Instant to, MeasurementResolution resolution) {
        String view = switch (resolution) {
            case MINUTE -> "telemetry.measurements_1m";
            case HOUR -> "telemetry.measurements_1h";
            case RAW -> throw new IllegalArgumentException("Raw resolution has no aggregate view");
        };
        return jdbc.query(
                AGGREGATED.formatted(view),
                (rs, rowNum) -> new MeasurementPoint(
                        rs.getObject("bucket", OffsetDateTime.class).toInstant(),
                        rs.getDouble("avg_value"),
                        rs.getDouble("min_value"),
                        rs.getDouble("max_value"),
                        rs.getLong("samples")),
                deviceId,
                metric,
                queryBound(from),
                queryBound(to));
    }

    private static OffsetDateTime queryBound(Instant instant) {
        // timestamptz хранит микросекунды. Округление вверх сохраняет смысл сравнений >= и <.
        int remainder = instant.getNano() % 1_000;
        Instant rounded = remainder == 0 ? instant : instant.plusNanos(1_000 - remainder);
        return rounded.atOffset(ZoneOffset.UTC);
    }
}
