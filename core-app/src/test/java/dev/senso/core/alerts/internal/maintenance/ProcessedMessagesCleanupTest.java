package dev.senso.core.alerts.internal.maintenance;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.senso.core.alerts.internal.config.AlertProperties;
import dev.senso.core.alerts.internal.persistence.AlertIngestStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ProcessedMessagesCleanupTest {

    private static final Instant NOW = Instant.parse("2026-12-03T09:00:00Z");

    @Test
    void deletesMarksOlderThanTheConfiguredRetention() {
        AlertIngestStore store = mock(AlertIngestStore.class);
        ProcessedMessagesCleanup cleanup = new ProcessedMessagesCleanup(
                store, new AlertProperties(Duration.ofDays(7)), Clock.fixed(NOW, ZoneOffset.UTC));

        cleanup.cleanup();

        verify(store).deleteProcessedBefore(NOW.minus(Duration.ofDays(7)));
    }
}
