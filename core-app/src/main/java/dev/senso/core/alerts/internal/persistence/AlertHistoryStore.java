package dev.senso.core.alerts.internal.persistence;

import dev.senso.core.alerts.api.AlertTransition;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Запись истории выполняется в той же транзакции, что и изменение алерта. */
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

    /** История содержит по одной записи на фактический переход состояния. */
    public List<AlertTransition> list(UUID alertId) {
        return jdbc.query(
                """
                SELECT at, actor, action, details FROM alerts.alert_history
                WHERE alert_id = ? ORDER BY at, id
                """,
                (rs, row) -> new AlertTransition(
                        rs.getObject("at", OffsetDateTime.class).toInstant(),
                        rs.getObject("actor", UUID.class),
                        rs.getString("action"),
                        jsonMapper.readValue(rs.getString("details"), new TypeReference<Map<String, Object>>() {})),
                alertId);
    }

    public enum HistoryAction {
        RAISED,
        ACKNOWLEDGED,
        RESOLVED
    }
}
