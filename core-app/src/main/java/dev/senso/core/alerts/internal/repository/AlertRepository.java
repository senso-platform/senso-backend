package dev.senso.core.alerts.internal.repository;

import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.core.alerts.internal.domain.Alert;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AlertRepository extends JpaRepository<Alert, UUID> {

    /** Serializes lifecycle commands for one alert; the owner check happens after the lock. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Alert a where a.id = :id")
    Optional<Alert> lockById(@Param("id") UUID id);

    long countByStatusNot(AlertStatus status);

    /**
     * Keyset page ordered by {@code (last_occurred_at, id) DESC}. Every optional filter is applied in SQL, so a
     * foreign cursor cannot widen the owner scope.
     */
    @Query(value = """
            SELECT a.* FROM alerts.alerts a
            WHERE a.owner_id = :ownerId
              AND (CAST(:deviceId AS uuid) IS NULL OR a.device_id = CAST(:deviceId AS uuid))
              AND (CAST(:gatewayId AS uuid) IS NULL OR a.gateway_id = CAST(:gatewayId AS uuid))
              AND (CAST(:severity AS varchar) IS NULL OR a.severity = CAST(:severity AS varchar))
              AND (CAST(:status AS varchar) IS NULL OR a.status = CAST(:status AS varchar))
              AND (CAST(:source AS varchar) IS NULL OR a.source = CAST(:source AS varchar))
              AND (CAST(:fromAt AS timestamptz) IS NULL OR a.last_occurred_at >= CAST(:fromAt AS timestamptz))
              AND (CAST(:toAt AS timestamptz) IS NULL OR a.last_occurred_at <= CAST(:toAt AS timestamptz))
              AND (CAST(:cursorTime AS timestamptz) IS NULL
                   OR (a.last_occurred_at, a.id) < (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY a.last_occurred_at DESC, a.id DESC
            LIMIT :fetchSize
            """, nativeQuery = true)
    List<Alert> findPage(
            @Param("ownerId") UUID ownerId,
            @Param("deviceId") UUID deviceId,
            @Param("gatewayId") UUID gatewayId,
            @Param("severity") String severity,
            @Param("status") String status,
            @Param("source") String source,
            @Param("fromAt") Instant fromAt,
            @Param("toAt") Instant toAt,
            @Param("cursorTime") Instant cursorTime,
            @Param("cursorId") UUID cursorId,
            @Param("fetchSize") int fetchSize);
}
