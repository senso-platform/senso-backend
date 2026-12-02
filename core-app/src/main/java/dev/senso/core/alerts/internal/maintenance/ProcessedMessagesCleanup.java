package dev.senso.core.alerts.internal.maintenance;

import dev.senso.core.alerts.internal.config.AlertProperties;
import dev.senso.core.alerts.internal.persistence.AlertIngestStore;
import dev.senso.core.shared.role.WorkerRole;
import java.time.Clock;
import java.time.Instant;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Removes old {@code (gateway_id, message_id)} deduplication marks. A message redelivered after the retention
 * window would be processed again; the alert fingerprint upsert keeps that idempotent at the alert level.
 */
@Component
@WorkerRole
public class ProcessedMessagesCleanup {

    private static final Logger log = LoggerFactory.getLogger(ProcessedMessagesCleanup.class);

    private final AlertIngestStore ingestStore;
    private final AlertProperties properties;
    private final Clock clock;

    public ProcessedMessagesCleanup(AlertIngestStore ingestStore, AlertProperties properties, Clock clock) {
        this.ingestStore = ingestStore;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 300_000L)
    @SchedulerLock(name = "alerts.processed_messages_cleanup", lockAtMostFor = "PT10M")
    public void cleanup() {
        Instant cutoff = clock.instant().minus(properties.processedMessagesRetention());
        int deleted = ingestStore.deleteProcessedBefore(cutoff);
        if (deleted > 0) {
            log.info("Removed {} processed alert messages older than {}", deleted, cutoff);
        }
    }
}
