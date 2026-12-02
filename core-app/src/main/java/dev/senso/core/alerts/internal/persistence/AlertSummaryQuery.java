package dev.senso.core.alerts.internal.persistence;

import dev.senso.core.alerts.api.AlertSummary;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Badge counters: one scan over the owner's alerts, using the same data as the journal. */
@Repository
public class AlertSummaryQuery {

    static final String SUMMARY = """
            SELECT
                COUNT(*) FILTER (WHERE status = 'OPEN') AS open_count,
                COUNT(*) FILTER (WHERE status = 'ACKNOWLEDGED') AS acknowledged_count,
                COUNT(*) FILTER (WHERE status = 'RESOLVED') AS resolved_count,
                COUNT(*) FILTER (WHERE status <> 'RESOLVED' AND severity = 'CRITICAL') AS critical_unresolved,
                COUNT(*) FILTER (WHERE status <> 'RESOLVED' AND severity = 'WARNING') AS warning_unresolved,
                COUNT(*) FILTER (WHERE status <> 'RESOLVED' AND severity = 'INFO') AS info_unresolved
            FROM alerts.alerts
            WHERE owner_id = ?
            """;

    private final JdbcTemplate jdbc;

    public AlertSummaryQuery(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public AlertSummary summarize(UUID ownerId) {
        return jdbc.queryForObject(
                SUMMARY,
                (rs, rowNum) -> new AlertSummary(
                        rs.getLong("open_count"),
                        rs.getLong("acknowledged_count"),
                        rs.getLong("resolved_count"),
                        rs.getLong("critical_unresolved"),
                        rs.getLong("warning_unresolved"),
                        rs.getLong("info_unresolved")),
                ownerId);
    }
}
