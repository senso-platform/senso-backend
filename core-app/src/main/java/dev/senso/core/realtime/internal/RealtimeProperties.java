package dev.senso.core.realtime.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Настройки потока: лимит устройств, частота, срок жизни, лимит потоков на пользователя. */
@ConfigurationProperties(prefix = "senso.realtime")
public record RealtimeProperties(
        @DefaultValue("20") int maxDevicesPerStream,
        @DefaultValue("1s") Duration liveMinInterval,
        @DefaultValue("15m") Duration maxConnectionDuration,
        @DefaultValue("5") int maxConnectionsPerUser) {}
