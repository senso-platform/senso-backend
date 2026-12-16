package dev.senso.core.realtime.internal.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.senso.core.realtime.internal.RealtimeStreamService;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.core.shared.web.ProblemDetailsAdvice;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.ProblemTypes;
import dev.senso.kernel.id.Ids;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Тесты HTTP-эндпоинта /api/v1/stream. */
class RealtimeStreamControllerTest {

    private final RealtimeStreamService streams = mock(RealtimeStreamService.class);
    private final UUID user = Ids.newId();

    private final java.time.Instant expiration = java.time.Instant.parse("2026-12-16T12:00:00Z");

    @Test
    void anonymousRequestIsUnauthorized() throws Exception {
        MockMvcBuilders.standaloneSetup(new RealtimeStreamController(streams, new CurrentUserId()))
                .setControllerAdvice(new ProblemDetailsAdvice())
                .build()
                .perform(get("/stream"))
                .andExpect(status().isUnauthorized());
        verify(streams, never()).open(any(), any(), any());
    }

    @Test
    void authenticatedUserGetsAsyncStreamForRequestedDevices() throws Exception {
        UUID first = Ids.newId();
        UUID second = Ids.newId();
        when(streams.open(eq(user), any(), eq(expiration))).thenReturn(new SseEmitter());

        mvc().perform(get("/stream").param("deviceIds", first + "," + second))
                .andExpect(request().asyncStarted());

        verify(streams).open(user, List.of(first, second), expiration);
    }

    @Test
    void foreignDeviceIsNotFound() throws Exception {
        UUID foreign = Ids.newId();
        when(streams.open(user, List.of(foreign), expiration)).thenThrow(new NotFoundException("Device not found"));

        mvc().perform(get("/stream").param("deviceIds", foreign.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.NOT_FOUND));
    }

    @Test
    void malformedDeviceIdIsBadRequest() throws Exception {
        mvc().perform(get("/stream").param("deviceIds", "not-a-uuid")).andExpect(status().isBadRequest());
        verify(streams, never()).open(any(), any(), any());
    }

    private MockMvc mvc() {
        CurrentUserId userId = mock(CurrentUserId.class);
        when(userId.get()).thenReturn(user);
        when(userId.expiresAt()).thenReturn(expiration);
        return MockMvcBuilders.standaloneSetup(new RealtimeStreamController(streams, userId))
                .setControllerAdvice(new ProblemDetailsAdvice())
                .build();
    }
}
