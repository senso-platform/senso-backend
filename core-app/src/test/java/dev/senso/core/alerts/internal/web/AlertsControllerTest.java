package dev.senso.core.alerts.internal.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.senso.core.alerts.api.AlertCommands;
import dev.senso.core.alerts.api.AlertFilter;
import dev.senso.core.alerts.api.AlertQueries;
import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.core.alerts.api.AlertSummary;
import dev.senso.core.alerts.api.AlertTransition;
import dev.senso.core.alerts.internal.mapping.AlertWebMapper;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.core.shared.web.ProblemDetailsAdvice;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.id.Ids;
import dev.senso.kernel.page.CursorPage;
import dev.senso.kernel.page.PageRequestParams;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AlertsControllerTest {
    private final UUID user = Ids.newId();
    private final UUID alert = Ids.newId();
    private final CurrentUserId current = mock(CurrentUserId.class);
    private final AlertCommands commands = mock(AlertCommands.class);
    private final AlertQueries queries = mock(AlertQueries.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
                    new AlertsController(queries, commands, current, Mappers.getMapper(AlertWebMapper.class)))
            .setControllerAdvice(new ProblemDetailsAdvice())
            .build();

    @Test
    void filtersUseUtcAndAuthenticatedOwner() throws Exception {
        when(current.get()).thenReturn(user);
        var filter = new AlertFilter(
                null,
                null,
                AlertSeverity.WARNING,
                AlertStatus.OPEN,
                AlertSource.GATEWAY_IDS,
                Instant.parse("2026-12-16T10:00:00Z"),
                null);
        when(queries.list(user, filter, PageRequestParams.of(5, "page"))).thenReturn(CursorPage.empty());
        mvc.perform(get("/alerts")
                        .param("status", "OPEN")
                        .param("source", "GATEWAY_IDS")
                        .param("severity", "WARNING")
                        .param("limit", "5")
                        .param("cursor", "page")
                        .param("from", "2026-12-16T13:00:00+03:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.nextCursor").doesNotHaveJsonPath());
        mvc.perform(get("/alerts").param("severity", "INVALID")).andExpect(status().isBadRequest());
    }

    @Test
    void summaryAndHistoryAreMapped() throws Exception {
        when(current.get()).thenReturn(user);
        when(queries.summary(user)).thenReturn(new AlertSummary(2, 1, 8, 1, 1, 1));
        mvc.perform(get("/alerts/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unresolved").value(3));
        when(queries.history(user, alert))
                .thenReturn(List.of(new AlertTransition(Instant.EPOCH, null, "RAISED", Map.of("code", "TEST"))));
        mvc.perform(get("/alerts/{id}/history", alert))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].action").value("RAISED"))
                .andExpect(jsonPath("$.items[0].details.code").value("TEST"));
    }

    @Test
    void hiddenAlertsStayHiddenAcrossAllRoutes() throws Exception {
        when(current.get()).thenReturn(user);
        var error = new NotFoundException("Alert not found");
        when(queries.find(user, alert)).thenThrow(error);
        when(queries.history(user, alert)).thenThrow(error);
        when(commands.acknowledge(user, alert)).thenThrow(error);
        when(commands.resolve(user, alert)).thenThrow(error);
        for (var request : List.of(
                get("/alerts/{id}", alert),
                get("/alerts/{id}/history", alert),
                post("/alerts/{id}:acknowledge", alert),
                post("/alerts/{id}:resolve", alert))) {
            mvc.perform(request)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.detail").value("Alert not found"));
        }
    }
}
