package dev.senso.core.alerts.internal.domain;

import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.kernel.error.ConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Alert aggregate. Ingestion creates/updates rows with a single {@code INSERT ... ON CONFLICT} statement
 * (see {@code AlertIngestStore}); the entity is loaded for reads and for owner lifecycle commands.
 */
@Entity
@Table(name = "alerts", schema = "alerts")
public class Alert {

    @Id
    private UUID id;

    @Column(name = "owner_id", nullable = false)
    private UUID ownerId;

    @Column(name = "gateway_id", nullable = false)
    private UUID gatewayId;

    @Column(name = "device_id")
    private UUID deviceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AlertSource source;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AlertSeverity severity;

    @Column(nullable = false, length = 64)
    private String code;

    @Column(nullable = false, columnDefinition = "text")
    private String message;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> details;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AlertStatus status;

    @Column(nullable = false, length = 128)
    private String fingerprint;

    @Column(nullable = false)
    private int occurrences;

    @Column(name = "first_occurred_at", nullable = false)
    private Instant firstOccurredAt;

    @Column(name = "last_occurred_at", nullable = false)
    private Instant lastOccurredAt;

    @Column(name = "acknowledged_by")
    private UUID acknowledgedBy;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    @Column(name = "resolved_by")
    private UUID resolvedBy;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Alert() {}

    /** Full constructor for tests and for loading rows created outside JPA. */
    public Alert(
            UUID id,
            UUID ownerId,
            UUID gatewayId,
            UUID deviceId,
            AlertSource source,
            AlertSeverity severity,
            String code,
            String message,
            Map<String, Object> details,
            AlertStatus status,
            String fingerprint,
            int occurrences,
            Instant firstOccurredAt,
            Instant lastOccurredAt,
            Instant createdAt) {
        this.id = id;
        this.ownerId = ownerId;
        this.gatewayId = gatewayId;
        this.deviceId = deviceId;
        this.source = source;
        this.severity = severity;
        this.code = code;
        this.message = message;
        this.details = copyDetails(details);
        this.status = status;
        this.fingerprint = fingerprint;
        this.occurrences = occurrences;
        this.firstOccurredAt = firstOccurredAt;
        this.lastOccurredAt = lastOccurredAt;
        this.createdAt = createdAt;
    }

    /** @return {@code true} if the status changed; repeating the same command is a no-op. */
    public boolean acknowledge(UUID actor, Instant now) {
        if (status == AlertStatus.ACKNOWLEDGED) {
            return false;
        }
        if (status != AlertStatus.OPEN) {
            throw new ConflictException("Alert cannot be acknowledged in status " + status);
        }
        this.status = AlertStatus.ACKNOWLEDGED;
        this.acknowledgedBy = actor;
        this.acknowledgedAt = now;
        return true;
    }

    /** @return {@code true} if the status changed; repeating resolve is a no-op. */
    public boolean resolve(UUID actor, Instant now) {
        if (status == AlertStatus.RESOLVED) {
            return false;
        }
        this.status = AlertStatus.RESOLVED;
        this.resolvedBy = actor;
        this.resolvedAt = now;
        return true;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOwnerId() {
        return ownerId;
    }

    public UUID getGatewayId() {
        return gatewayId;
    }

    public UUID getDeviceId() {
        return deviceId;
    }

    public AlertSource getSource() {
        return source;
    }

    public AlertSeverity getSeverity() {
        return severity;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public Map<String, Object> getDetails() {
        return details == null ? Map.of() : Collections.unmodifiableMap(details);
    }

    public AlertStatus getStatus() {
        return status;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public int getOccurrences() {
        return occurrences;
    }

    public Instant getFirstOccurredAt() {
        return firstOccurredAt;
    }

    public Instant getLastOccurredAt() {
        return lastOccurredAt;
    }

    public UUID getAcknowledgedBy() {
        return acknowledgedBy;
    }

    public Instant getAcknowledgedAt() {
        return acknowledgedAt;
    }

    public UUID getResolvedBy() {
        return resolvedBy;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    private static Map<String, Object> copyDetails(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source != null) {
            source.forEach((key, value) -> copy.put(key, copyValue(value)));
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Object copyValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put((String) key, copyValue(item)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            list.forEach(item -> copy.add(copyValue(item)));
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
