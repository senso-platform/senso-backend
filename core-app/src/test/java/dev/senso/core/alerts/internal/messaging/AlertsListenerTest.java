package dev.senso.core.alerts.internal.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.mqtt.Envelope;
import dev.senso.contracts.mqtt.MessageType;
import dev.senso.contracts.mqtt.payload.SecurityEventPayload;
import dev.senso.core.alerts.internal.service.AlertIngestService;
import dev.senso.kernel.id.Ids;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import tools.jackson.databind.json.JsonMapper;

class AlertsListenerTest {
    @Test
    void traceContextLivesOnlyForOneMessage() {
        var service = mock(AlertIngestService.class);
        var listener = new AlertsListener(service, JsonMapper.builder().build());
        var event = new SecurityEventPayload("sensor-1", "WARNING", "SPIKE", "spike", Instant.EPOCH, null, null);
        var envelope = new Envelope(
                1, Ids.newId(), "gw-test", MessageType.SECURITY_EVENT, Instant.EPOCH, "boot-test", 1L, event, null);
        var message = new ValidatedMessageV1(envelope, Instant.EPOCH, "gw-test", false);
        String trace = "0af7651916cd43dd8448eb211c80319c";
        when(service.accept(eq(message), any())).thenAnswer(invocation -> {
            assertThat(MDC.get("traceId")).isEqualTo(trace);
            assertThat(MDC.get("deviceId")).isEqualTo("sensor-1");
            return null;
        });
        try (var ignored = MDC.putCloseable("traceId", "outer")) {
            listener.onMessage(message, "00-" + trace + "-b7ad6b7169203331-01");
            org.mockito.Mockito.verify(service).accept(eq(message), any());
            assertThat(MDC.get("traceId")).isEqualTo("outer");
            assertThat(MDC.get("deviceId")).isNull();
        }
    }
}
