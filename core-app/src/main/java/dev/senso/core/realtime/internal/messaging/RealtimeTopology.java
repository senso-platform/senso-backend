package dev.senso.core.realtime.internal.messaging;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.core.shared.role.ApiRole;
import org.springframework.amqp.core.AnonymousQueue;
import org.springframework.amqp.core.Base64UrlNamingStrategy;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Очереди realtime: своя анонимная очередь у каждого инстанса. */
@Configuration(proxyBeanMethods = false)
@ApiRole
public class RealtimeTopology {

    public static final String NOTIFICATIONS_QUEUE_BEAN = "realtimeNotificationsQueue";
    public static final String LIVE_QUEUE_BEAN = "realtimeLiveQueue";

    static final String RAW_CONVERTER = "realtimeRawConverter";

    /** Оба листенера читают JSON сами. Типы Java из заголовков издателя не загружаем. */
    @Bean(name = RAW_CONVERTER, defaultCandidate = false)
    MessageConverter realtimeRawConverter() {
        return new MessageConverter() {
            @Override
            public Object fromMessage(Message message) {
                return message.getBody();
            }

            @Override
            public Message toMessage(Object object, MessageProperties properties) {
                throw new UnsupportedOperationException("Receive only");
            }
        };
    }

    @Bean(NOTIFICATIONS_QUEUE_BEAN)
    Queue realtimeNotificationsQueue() {
        return new AnonymousQueue(new Base64UrlNamingStrategy("senso.realtime.notifications."));
    }

    @Bean(LIVE_QUEUE_BEAN)
    Queue realtimeLiveQueue() {
        return new AnonymousQueue(new Base64UrlNamingStrategy("senso.realtime.live."));
    }

    @Bean
    Declarables realtimeDeclarables(@Qualifier(NOTIFICATIONS_QUEUE_BEAN) Queue notificationsQueue) {
        FanoutExchange notifications = new FanoutExchange(Exchanges.NOTIFICATIONS, true, false);
        // Привязки к senso.live создаются по подписке.
        TopicExchange live = new TopicExchange(Exchanges.LIVE, true, false);
        return new Declarables(
                notifications, live, BindingBuilder.bind(notificationsQueue).to(notifications));
    }
}
