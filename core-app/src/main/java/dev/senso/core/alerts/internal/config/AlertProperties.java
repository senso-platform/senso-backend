package dev.senso.core.alerts.internal.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings of the alerts module. */
@ConfigurationProperties(prefix = "senso.alerts")
public record AlertProperties(Duration processedMessagesRetention) {

    public AlertProperties {
        if (processedMessagesRetention == null) {
            processedMessagesRetention = Duration.ofDays(7);
        }
        if (processedMessagesRetention.isNegative() || processedMessagesRetention.isZero()) {
            throw new IllegalArgumentException("senso.alerts.processed-messages-retention must be positive");
        }
    }
}
