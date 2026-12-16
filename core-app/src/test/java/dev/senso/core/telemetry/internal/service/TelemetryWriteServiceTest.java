package dev.senso.core.telemetry.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.mqtt.Envelope;
import dev.senso.contracts.mqtt.MessageType;
import dev.senso.core.devices.api.Connectivity;
import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.devices.api.DeviceStatus;
import dev.senso.core.devices.api.DeviceView;
import dev.senso.core.telemetry.internal.messaging.LiveValuesPublisher;
import dev.senso.core.telemetry.internal.persistence.Measurement;
import dev.senso.core.telemetry.internal.persistence.MeasurementWriter;
import dev.senso.core.telemetry.internal.persistence.MeasurementWriter.BatchResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class TelemetryWriteServiceTest {

    private static final String GATEWAY = "gw-emulator-01";
    private static final Instant TS = Instant.parse("2026-11-05T10:15:29.500Z");
    private static final Instant RECEIVED_AT = Instant.parse("2026-11-05T10:15:31Z");
    private static final UUID FRIDGE = UUID.fromString("0195f3c2-0000-7000-8000-000000000001");
    private static final UUID HALL = UUID.fromString("0195f3c2-0000-7000-8000-000000000002");

    private final DeviceQueries devices = mock(DeviceQueries.class);
    private final MeasurementWriter writer = mock(MeasurementWriter.class);
    private final LiveValuesPublisher live = mock(LiveValuesPublisher.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final TelemetryWriteService service = new TelemetryWriteService(
            devices, writer, live, JsonMapper.builder().build(), meters);

    @Test
    @SuppressWarnings("unchecked")
    void writesOneRowPerMetricOfActiveDevices() {
        when(devices.resolveAnyStatus(GATEWAY, "sensor-fridge-01")).thenReturn(device(FRIDGE, DeviceStatus.ACTIVE));
        when(devices.resolveAnyStatus(GATEWAY, "sensor-hall-02")).thenReturn(device(HALL, DeviceStatus.ACTIVE));
        when(writer.write(any(), eq(RECEIVED_AT)))
                .thenAnswer(call -> new BatchResult(OptionalInt.of(4), call.getArgument(0)));

        var message = message();
        TelemetryWriteService.WriteResult result = service.write(message, "trace");

        ArgumentCaptor<List<Measurement>> rows = ArgumentCaptor.forClass(List.class);
        verify(writer).write(rows.capture(), eq(RECEIVED_AT));
        assertThat(rows.getValue())
                .containsExactlyInAnyOrder(
                        new Measurement(TS, FRIDGE, "temperature", 4.2),
                        new Measurement(TS, FRIDGE, "humidity", 41.0),
                        new Measurement(TS, HALL, "temperature", 21.7),
                        new Measurement(TS, HALL, "co2_ppm", 640.0));
        verify(live).publishAfterCommit(GATEWAY, message.envelope().messageId(), "trace", rows.getValue());
        assertThat(result.rows()).isEqualTo(4);
        assertThat(meters.get(TelemetryWriteService.WRITTEN).counter().count()).isEqualTo(4);
        assertThat(meters.get(TelemetryWriteService.WRITE_TIMER).timer().count())
                .isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void dropsValuesOfUnknownAndInactiveDevices() {
        when(devices.resolveAnyStatus(GATEWAY, "sensor-fridge-01")).thenReturn(Optional.empty());
        when(devices.resolveAnyStatus(GATEWAY, "sensor-hall-02")).thenReturn(device(HALL, DeviceStatus.PENDING));
        when(writer.write(any(), any())).thenReturn(new BatchResult(OptionalInt.of(0), List.of()));

        TelemetryWriteService.WriteResult result = service.write(message(), null);

        ArgumentCaptor<List<Measurement>> rows = ArgumentCaptor.forClass(List.class);
        verify(writer).write(rows.capture(), any());
        assertThat(rows.getValue()).isEmpty();
        assertThat(result.droppedUnknown()).isEqualTo(2);
        assertThat(result.droppedInactive()).isEqualTo(2);
        assertThat(dropped(TelemetryWriteService.UNKNOWN_DEVICE)).isEqualTo(2);
        assertThat(dropped(TelemetryWriteService.INACTIVE_DEVICE)).isEqualTo(2);
    }

    @Test
    void duplicatesAreNotCountedAsWritten() {
        when(devices.resolveAnyStatus(any(), any())).thenReturn(device(FRIDGE, DeviceStatus.ACTIVE));
        when(writer.write(any(), any())).thenReturn(new BatchResult(OptionalInt.of(0), List.of()));

        var message = message();
        service.write(message, null);

        assertThat(meters.get(TelemetryWriteService.WRITTEN).counter().count()).isZero();
        verify(live).publishAfterCommit(GATEWAY, message.envelope().messageId(), null, List.of());
    }

    @Test
    void unknownInsertCountDoesNotFakeTheMetric() {
        when(devices.resolveAnyStatus(any(), any())).thenReturn(device(FRIDGE, DeviceStatus.ACTIVE));
        when(writer.write(any(), any())).thenReturn(new BatchResult(OptionalInt.empty(), List.of()));

        TelemetryWriteService.WriteResult result = service.write(message(), null);

        assertThat(result.inserted()).isEmpty();
        assertThat(meters.get(TelemetryWriteService.WRITTEN).counter().count()).isZero();
    }

    private double dropped(String reason) {
        return meters.get(TelemetryWriteService.DROPPED)
                .tag("reason", reason)
                .counter()
                .count();
    }

    private static Optional<DeviceView> device(UUID id, DeviceStatus status) {
        return Optional.of(new DeviceView(
                id,
                id,
                "sensor",
                null,
                "TEMPERATURE",
                status,
                List.of(),
                Map.of(),
                Connectivity.UNKNOWN,
                null,
                null,
                null,
                TS));
    }

    /** Как его отдаёт конвертер: payload — Map, а не record (ValidatedMessageV1.envelope.payload — Object). */
    private static ValidatedMessageV1 message() {
        Map<String, Object> payload = Map.of(
                "samples",
                List.of(
                        Map.of(
                                "deviceId",
                                "sensor-fridge-01",
                                "ts",
                                TS.toString(),
                                "metrics",
                                Map.of("temperature", 4.2, "humidity", 41.0)),
                        Map.of(
                                "deviceId",
                                "sensor-hall-02",
                                "ts",
                                TS.toString(),
                                "metrics",
                                Map.of("temperature", 21.7, "co2_ppm", 640))));
        Envelope envelope = new Envelope(
                1,
                UUID.fromString("0195f3c2-7d1e-7a4b-9c11-2b6f0e5a8d34"),
                GATEWAY,
                MessageType.TELEMETRY,
                Instant.parse("2026-11-05T10:15:30.120Z"),
                "0195f3b8-0a2b-7c3d-9e4f-a1b2c3d4e5f6",
                10423L,
                payload,
                null);
        return new ValidatedMessageV1(envelope, RECEIVED_AT, GATEWAY, false);
    }
}
