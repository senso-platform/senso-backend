package dev.senso.core.devices.internal.messaging;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.Queues;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.shared.role.WorkerRole;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@WorkerRole
@Configuration(proxyBeanMethods = false)
class DevicesTopology {

    @Bean
    Declarables devicesDeclarables() {
        var validated = new TopicExchange(Exchanges.VALIDATED, true, false);
        var dlq = new DirectExchange(Exchanges.DLQ, true, false);
        var inbound = QueueBuilder.durable(Queues.DEVICES_INBOUND)
                .quorum()
                .deadLetterExchange(Exchanges.DLQ)
                .deadLetterRoutingKey(RoutingKeys.DLQ_FAILED)
                .deliveryLimit(5)
                .build();
        return new Declarables(
                validated,
                dlq,
                inbound,
                BindingBuilder.bind(inbound).to(validated).with(RoutingKeys.DEVICE_DISCOVERED_V1),
                BindingBuilder.bind(inbound).to(validated).with(RoutingKeys.DEVICE_INVENTORY_V1),
                BindingBuilder.bind(inbound).to(validated).with(RoutingKeys.GATEWAY_STATUS_V1));
    }
}
