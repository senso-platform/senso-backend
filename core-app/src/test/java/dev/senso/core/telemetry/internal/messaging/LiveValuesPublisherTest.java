package dev.senso.core.telemetry.internal.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.Headers;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.telemetry.internal.persistence.Measurement;
import dev.senso.kernel.id.Ids;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class LiveValuesPublisherTest {

    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final LiveValuesPublisher publisher = new LiveValuesPublisher(rabbit, new SimpleMeterRegistry());

    @Test
    void sendsLatestInsertedSampleAfterCommit() {
        UUID device = Ids.newId();
        UUID messageId = Ids.newId();
        Instant now = Instant.parse("2026-12-16T12:00:00Z");
        TransactionSynchronizationManager.initSynchronization();
        try {
            publisher.publishAfterCommit(
                    "gw-test",
                    messageId,
                    "trace",
                    List.of(
                            new Measurement(now, device, "temperature", 5.0),
                            new Measurement(now.minusSeconds(1), device, "temperature", 3.0),
                            new Measurement(now, device, "humidity", 42.0)));

            verifyNoInteractions(rabbit);
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

            var props = ArgumentCaptor.forClass(MessagePostProcessor.class);
            var expected = new LiveValuesPublisher.LiveValue(
                    device, now.toString(), Map.of("temperature", 5.0, "humidity", 42.0));
            verify(rabbit)
                    .convertAndSend(
                            eq(Exchanges.LIVE), eq(RoutingKeys.liveDevice(device)), eq(expected), props.capture());
            var properties = props.getValue()
                    .postProcessMessage(new Message(new byte[0]))
                    .getMessageProperties();
            assertThat(properties.getHeaders())
                    .containsEntry(Headers.X_GATEWAY_ID, "gw-test")
                    .containsEntry(Headers.X_MESSAGE_ID, messageId.toString())
                    .containsEntry(Headers.TRACEPARENT, "trace");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void emptyBatchDoesNotSendAnything() {
        publisher.publishAfterCommit("gw-test", Ids.newId(), null, List.of());
        verifyNoInteractions(rabbit);
    }
}
