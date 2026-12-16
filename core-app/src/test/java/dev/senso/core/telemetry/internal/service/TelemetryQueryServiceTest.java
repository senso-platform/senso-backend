package dev.senso.core.telemetry.internal.service;

import static dev.senso.core.telemetry.internal.domain.MeasurementResolution.HOUR;
import static dev.senso.core.telemetry.internal.domain.MeasurementResolution.MINUTE;
import static dev.senso.core.telemetry.internal.domain.MeasurementResolution.RAW;
import static dev.senso.core.telemetry.internal.service.TelemetryQueryService.MAX_RAW_POINTS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.support.OwnershipTestSupport;
import dev.senso.core.telemetry.internal.domain.MeasurementPoint;
import dev.senso.core.telemetry.internal.persistence.MeasurementReader;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.ValidationException;
import dev.senso.kernel.id.Ids;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TelemetryQueryServiceTest {

    private static final Instant FROM = Instant.parse("2026-12-16T00:00:00Z");
    private static final String METRIC = "temperature";

    private final UUID owner = OwnershipTestSupport.OWNER;
    private final UUID device = Ids.newId();
    private final DeviceQueries devices = mock(DeviceQueries.class);
    private final MeasurementReader reader = mock(MeasurementReader.class);
    private final TelemetryQueryService service = new TelemetryQueryService(devices, reader);

    @Test
    void rawLimitIncludesExactlySixHoursAndTenThousandPoints() {
        Instant to = FROM.plus(6, ChronoUnit.HOURS);
        var point = new MeasurementPoint(FROM, 4.2, null, null, null);
        when(reader.raw(device, METRIC, FROM, to, MAX_RAW_POINTS + 1))
                .thenReturn(Collections.nCopies(MAX_RAW_POINTS, point));

        var history = service.history(owner, device, METRIC, FROM, to, null);

        assertThat(history.resolution()).isEqualTo(RAW);
        assertThat(history.points()).hasSize(MAX_RAW_POINTS);
    }

    @Test
    void rawRowOverflowFallsBackToMinuteAggregates() {
        Instant to = FROM.plusSeconds(1);
        var point = new MeasurementPoint(FROM, 4.2, null, null, null);
        var bucket = new MeasurementPoint(FROM, 3.5, 1.0, 4.5, 3L);
        when(reader.raw(device, METRIC, FROM, to, MAX_RAW_POINTS + 1))
                .thenReturn(Collections.nCopies(MAX_RAW_POINTS + 1, point));
        when(reader.aggregated(device, METRIC, FROM, to, MINUTE)).thenReturn(List.of(bucket));

        var history = service.history(owner, device, METRIC, FROM, to, "raw");

        assertThat(history.resolution()).isEqualTo(MINUTE);
        assertThat(history.points()).containsExactly(bucket);
    }

    @Test
    void longRawWindowFallsBackToHours() {
        Instant to = FROM.plus(365, ChronoUnit.DAYS);
        assertThat(service.history(owner, device, METRIC, FROM, to, "raw").resolution())
                .isEqualTo(HOUR);
    }

    @Test
    void invalidAndOversizedRangesDoNotQueryMeasurements() {
        assertThatThrownBy(() -> service.history(owner, device, METRIC, FROM, FROM, "raw"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.history(owner, device, METRIC, FROM, FROM.plus(7, ChronoUnit.DAYS), "1m"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.history(owner, device, METRIC, FROM, FROM.plus(366, ChronoUnit.DAYS), "1h"))
                .isInstanceOf(ValidationException.class);
        verifyNoInteractions(reader);
    }

    @Test
    void foreignDeviceIsHiddenBeforeQueryingMeasurements() {
        UUID stranger = OwnershipTestSupport.STRANGER;
        when(devices.find(stranger, device)).thenThrow(new NotFoundException("Device not found"));

        OwnershipTestSupport.assertHiddenFromStranger(() -> service.latest(stranger, device));
        OwnershipTestSupport.assertHiddenFromStranger(
                () -> service.history(stranger, device, METRIC, FROM, FROM.plusSeconds(1), "raw"));
        verifyNoInteractions(reader);
    }
}
