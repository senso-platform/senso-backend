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
import dev.senso.core.shared.web.ProblemDetailsAdvice;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.ProblemTypes;
import dev.senso.kernel.id.Ids;
import dev.senso.kernel.security.CurrentUserId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Тесты HTTP-эндпоинта /api/v1/stream. */
class RealtimeStreamControllerTest {

    private final RealtimeStreamService streams = mock(RealtimeStreamService.class);
    private final UUID user = Ids.newId();

    @Test
    void withoutSecurityContextStreamIsUnauthorized() throws Exception {
        mvc(null)
                .perform(get(RealtimeStreamController.PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.type").value(ProblemTypes.UNAUTHORIZED));
        verify(streams, never()).open(any(), any());
    }

    @Test
    void anonymousRequestIsUnauthorized() throws Exception {
        mvc(Optional::empty).perform(get(RealtimeStreamController.PATH)).andExpect(status().isUnauthorized());
        verify(streams, never()).open(any(), any());
    }

    @Test
    void authenticatedUserGetsAsyncStreamForRequestedDevices() throws Exception {
        UUID first = Ids.newId();
        UUID second = Ids.newId();
        when(streams.open(eq(user), any())).thenReturn(new SseEmitter());

        mvc(() -> Optional.of(user))
                .perform(get(RealtimeStreamController.PATH).param("deviceIds", first + "," + second))
                .andExpect(request().asyncStarted());

        verify(streams).open(user, List.of(first, second));
    }

    @Test
    void foreignDeviceIsNotFound() throws Exception {
        UUID foreign = Ids.newId();
        when(streams.open(user, List.of(foreign))).thenThrow(new NotFoundException("Device not found"));

        mvc(() -> Optional.of(user))
                .perform(get(RealtimeStreamController.PATH).param("deviceIds", foreign.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value(ProblemTypes.NOT_FOUND));
    }

    @Test
    void malformedDeviceIdIsBadRequest() throws Exception {
        mvc(() -> Optional.of(user))
                .perform(get(RealtimeStreamController.PATH).param("deviceIds", "not-a-uuid"))
                .andExpect(status().isBadRequest());
        verify(streams, never()).open(any(), any());
    }

    @SuppressWarnings("unchecked")
    private MockMvc mvc(CurrentUserId currentUser) {
        ObjectProvider<CurrentUserId> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(currentUser);
        return MockMvcBuilders.standaloneSetup(new RealtimeStreamController(streams, provider))
                .setControllerAdvice(new ProblemDetailsAdvice())
                .build();
    }
}
