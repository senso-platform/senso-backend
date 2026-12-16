package dev.senso.core.telemetry.internal.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.senso.kernel.id.Ids;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Подсчёт вставленных строк; сама вставка с {@code ON CONFLICT} — в {@code TelemetryWriteIT}. */
class MeasurementWriterTest {

    private static final Instant TS = Instant.parse("2026-11-05T10:00:00Z");
    private final Measurement a = new Measurement(TS, Ids.newId(), "temperature", 20);
    private final Measurement b = new Measurement(TS, Ids.newId(), "humidity", 40);

    @Test
    void countsOnlyInsertedRowsSkippingConflicts() {
        var batch = MeasurementWriter.batchResult(List.of(a, b), new int[] {1, 0});
        assertThat(batch.inserted()).isEqualTo(OptionalInt.of(1));
        assertThat(batch.confirmed()).containsExactly(a);
    }

    @Test
    void unknownCountWhenDriverGivesNoInfo() {
        var batch = MeasurementWriter.batchResult(List.of(a, b), new int[] {1, Statement.SUCCESS_NO_INFO});
        assertThat(batch.inserted()).isEmpty();
        assertThat(batch.confirmed()).containsExactly(a);
    }

    @Test
    void emptyBatchDoesNotTouchDatabase() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        var batch = new MeasurementWriter(jdbc).write(List.of(), TS);
        assertThat(batch.inserted()).isEqualTo(OptionalInt.of(0));
        assertThat(batch.confirmed()).isEmpty();
        verifyNoInteractions(jdbc);
    }
}
