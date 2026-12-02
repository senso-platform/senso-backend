package dev.senso.core.alerts.internal.messaging;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.Queues;
import dev.senso.contracts.messaging.RoutingKeys;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Inbound queue of the alerts module (AGENTS.md §6: the consumer declares its topology). The exchange arguments
 * repeat {@code deploy/rabbitmq/definitions.json}; duplicate declarations are idempotent.
 *
 * <p>{@code senso.notifications} is declared here because this module is the first publisher of alert
 * notifications. Realtime declares the same durable fanout exchange and binds its per-instance queues to it.
 */
@Configuration(proxyBeanMethods = false)
class AlertsTopology {

    /** Safety net if the worker dies mid-processing; handler failures are retried by the listener container. */
    static final int DELIVERY_LIMIT = 5;

    @Bean
    Declarables alertsDeclarables() {
        TopicExchange validated = new TopicExchange(Exchanges.VALIDATED, true, false);
        DirectExchange dlq = new DirectExchange(Exchanges.DLQ, true, false);
        FanoutExchange notifications = new FanoutExchange(Exchanges.NOTIFICATIONS, true, false);
        Queue inbound = QueueBuilder.durable(Queues.ALERTS_INBOUND)
                .quorum()
                .deadLetterExchange(Exchanges.DLQ)
                .deadLetterRoutingKey(RoutingKeys.DLQ_FAILED)
                .deliveryLimit(DELIVERY_LIMIT)
                .build();
        return new Declarables(
                validated,
                dlq,
                notifications,
                inbound,
                BindingBuilder.bind(inbound).to(validated).with(RoutingKeys.SECURITY_EVENT_V1));
    }
}
