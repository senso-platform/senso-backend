package dev.senso.core.telemetry.internal.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.core.shared.web.ProblemDetailsAdvice;
import dev.senso.core.support.OwnershipTestSupport;
import dev.senso.core.telemetry.internal.domain.MeasurementPoint;
import dev.senso.core.telemetry.internal.persistence.Measurement;
import dev.senso.core.telemetry.internal.persistence.MeasurementReader;
import dev.senso.core.telemetry.internal.service.TelemetryQueryService;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.ProblemTypes;
import dev.senso.kernel.id.Ids;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class TelemetryControllerTest {

    private static final String LATEST = "/devices/{id}/latest";
    private static final String HISTORY = "/devices/{id}/measurements";
    private static final Instant FROM = Instant.parse("2026-12-16T12:00:00Z");
    private static final Instant TO = FROM.plusSeconds(1);

    private final UUID id = Ids.newId();
    private final DeviceQueries devices = mock(DeviceQueries.class);
    private final MeasurementReader reader = mock(MeasurementReader.class);
    private final CurrentUserId currentUser = mock(CurrentUserId.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(currentUser.get()).thenReturn(OwnershipTestSupport.OWNER);
        mvc = MockMvcBuilders.standaloneSetup(
                        new TelemetryController(currentUser, new TelemetryQueryService(devices, reader)))
                .setControllerAdvice(new ProblemDetailsAdvice())
                .build();
    }

    @Test
    void latestShowsDeviceUuidAndValues() throws Exception {
        when(reader.latest(id)).thenReturn(List.of(new Measurement(FROM, id, "temperature", 4.2)));

        mvc.perform(get(LATEST, id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].deviceId").value(id.toString()))
                .andExpect(jsonPath("$[0].metric").value("temperature"))
                .andExpect(jsonPath("$[0].value").value(4.2));
    }

    @Test
    void historyUsesRawResolutionByDefault() throws Exception {
        when(reader.raw(id, "temperature", FROM, TO, 10_001))
                .thenReturn(List.of(new MeasurementPoint(FROM, 4.2, null, null, null)));

        mvc.perform(get(HISTORY, id)
                        .param("metric", "temperature")
                        .param("from", FROM.toString())
                        .param("to", TO.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolution").value("raw"))
                .andExpect(jsonPath("$.points[0].value").value(4.2));
    }

    @Test
    void bothEndpointsHideForeignDevice() throws Exception {
        UUID stranger = OwnershipTestSupport.STRANGER;
        when(currentUser.get()).thenReturn(stranger);
        when(devices.find(stranger, id)).thenThrow(new NotFoundException("Device not found"));

        mvc.perform(get(LATEST, id))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.NOT_FOUND));
        mvc.perform(get(HISTORY, id)
                        .param("metric", "temperature")
                        .param("from", FROM.toString())
                        .param("to", TO.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.NOT_FOUND));
        verifyNoInteractions(reader);
    }
}
