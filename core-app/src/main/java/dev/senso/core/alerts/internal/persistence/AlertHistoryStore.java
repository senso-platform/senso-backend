package dev.senso.core.alerts.internal.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Append-only lifecycle audit. History writes are part of the same transaction as the alert change. */
@Repository
public class AlertHistoryStore {

    static final String INSERT = """
            INSERT INTO alerts.alert_history (alert_id, at, actor, action, details)
            VALUES (?, ?, ?, ?, CAST(? AS jsonb))
            """;

    private final JdbcTemplate jdbc;
    private final JsonMapper jsonMapper;

    public AlertHistoryStore(JdbcTemplate jdbc, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
    }

    public void append(UUID alertId, UUID actor, HistoryAction action, Map<String, Object> details, Instant at) {
        String json = jsonMapper.writeValueAsString(details == null ? Map.of() : details);
        jdbc.update(INSERT, alertId, OffsetDateTime.ofInstant(at, ZoneOffset.UTC), actor, action.name(), json);
    }

    /** Actions are a closed set enforced by the DB CHECK constraint. */
    public enum HistoryAction {
        RAISED,
        ACKNOWLEDGED,
        RESOLVED
    }
}
