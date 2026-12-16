package dev.senso.core.telemetry.internal.persistence;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Горячий путь записи телеметрии (AGENTS.md §4): один {@code batchUpdate} на сообщение, без JPA. Повтор того же
 * измерения ({@code device_id, metric, ts} — первичный ключ) молча пропускается, поэтому приёмник идемпотентен.
 */
@Repository
public class MeasurementWriter {

    static final String INSERT = "INSERT INTO telemetry.measurements (ts, device_id, metric, value, received_at) "
            + "VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING";

    private final JdbcTemplate jdbc;

    public MeasurementWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public BatchResult write(List<Measurement> rows, Instant receivedAt) {
        if (rows.isEmpty()) {
            return new BatchResult(OptionalInt.of(0), List.of());
        }
        int[] counts = jdbc.batchUpdate(INSERT, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                Measurement row = rows.get(i);
                // pgjdbc не принимает Instant напрямую; OffsetDateTime в UTC пишется в timestamptz без сдвигов.
                ps.setObject(1, row.ts().atOffset(ZoneOffset.UTC));
                ps.setObject(2, row.deviceId());
                ps.setString(3, row.metric());
                ps.setDouble(4, row.value());
                ps.setObject(5, receivedAt.atOffset(ZoneOffset.UTC));
            }

            @Override
            public int getBatchSize() {
                return rows.size();
            }
        });
        return batchResult(rows, counts);
    }

    static BatchResult batchResult(List<Measurement> rows, int[] counts) {
        List<Measurement> confirmed = new ArrayList<>();
        boolean exact = true;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == Statement.SUCCESS_NO_INFO) {
                exact = false;
            } else if (counts[i] > 0) {
                confirmed.add(rows.get(i));
            }
        }
        return new BatchResult(exact ? OptionalInt.of(confirmed.size()) : OptionalInt.empty(), List.copyOf(confirmed));
    }

    /**
     * @param inserted число записанных строк, если драйвер сообщил все счётчики
     * @param confirmed строки, о которых известно, что они вставлены, а не пропущены из-за конфликта
     */
    public record BatchResult(OptionalInt inserted, List<Measurement> confirmed) {}
}
