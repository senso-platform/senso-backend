package dev.senso.core.alerts.internal.persistence;

import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Transactional write side of alert ingestion. One statement upserts by fingerprint, so concurrent deliveries of
 * the same series cannot create two OPEN rows: the partial unique index {@code ux_alerts_open_fingerprint} is the
 * single source of truth. {@code processed_messages} makes redelivery of the same {@code messageId} a no-op.
 */
@Repository
public class AlertIngestStore {

    static final String MARK_PROCESSED = """
            INSERT INTO alerts.processed_messages (gateway_id, message_id, processed_at)
            VALUES (?, ?, ?) ON CONFLICT DO NOTHING
            """;

    static final String UPSERT = """
            INSERT INTO alerts.alerts (
                id, owner_id, gateway_id, device_id, source, severity, code, message, details, status,
                fingerprint, occurrences, first_occurred_at, last_occurred_at, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), 'OPEN', ?, 1, ?, ?, ?)
            ON CONFLICT (fingerprint) WHERE status IN ('OPEN', 'ACKNOWLEDGED')
            DO UPDATE SET
                occurrences = alerts.alerts.occurrences + 1,
                device_id = COALESCE(alerts.alerts.device_id, EXCLUDED.device_id),
                severity = EXCLUDED.severity,
                message = EXCLUDED.message,
                details = EXCLUDED.details,
                first_occurred_at = LEAST(alerts.alerts.first_occurred_at, EXCLUDED.first_occurred_at),
                last_occurred_at = GREATEST(alerts.alerts.last_occurred_at, EXCLUDED.last_occurred_at)
            RETURNING id, occurrences, first_occurred_at, last_occurred_at, (xmax = 0) AS inserted
            """;

    static final String DELETE_PROCESSED_BEFORE = "DELETE FROM alerts.processed_messages WHERE processed_at < ?";

    private final JdbcTemplate jdbc;

    public AlertIngestStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @return {@code true} for the first delivery of this gateway message, {@code false} for a redelivery. */
    public boolean markProcessed(UUID gatewayId, UUID messageId, Instant now) {
        int inserted = jdbc.update(MARK_PROCESSED, gatewayId, messageId, utc(now));
        return inserted == 1;
    }

    /** Inserts a new OPEN alert or extends the currently OPEN/ACKNOWLEDGED one with the same fingerprint. */
    public UpsertResult upsert(AlertWrite write, String detailsJson) {
        return jdbc.queryForObject(
                UPSERT,
                (rs, rowNum) -> upsertResult(rs),
                write.id(),
                write.ownerId(),
                write.gatewayId(),
                write.deviceId(),
                write.source().name(),
                write.severity().name(),
                write.code(),
                write.message(),
                detailsJson,
                write.fingerprint(),
                utc(write.occurredAt()),
                utc(write.occurredAt()),
                utc(write.createdAt()));
    }

    public int deleteProcessedBefore(Instant cutoff) {
        return jdbc.update(DELETE_PROCESSED_BEFORE, utc(cutoff));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static UpsertResult upsertResult(ResultSet rs) throws SQLException {
        return new UpsertResult(
                rs.getObject("id", UUID.class),
                rs.getBoolean("inserted"),
                rs.getInt("occurrences"),
                rs.getObject("first_occurred_at", OffsetDateTime.class).toInstant(),
                rs.getObject("last_occurred_at", OffsetDateTime.class).toInstant());
    }

    /** All values needed for one ingest attempt; {@code detailsJson} is serialized by the service. */
    public record AlertWrite(
            UUID id,
            UUID ownerId,
            UUID gatewayId,
            UUID deviceId,
            AlertSource source,
            AlertSeverity severity,
            String code,
            String message,
            String fingerprint,
            Instant occurredAt,
            Instant createdAt) {}

    /**
     * @param inserted {@code true} when this event opened the alert, {@code false} when it extended an existing one
     * @param firstOccurredAt minimum detected time across the series
     * @param lastOccurredAt latest detected time across the series
     */
    public record UpsertResult(
            UUID id, boolean inserted, int occurrences, Instant firstOccurredAt, Instant lastOccurredAt) {}
}
