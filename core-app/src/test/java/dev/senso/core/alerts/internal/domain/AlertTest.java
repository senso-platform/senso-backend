package dev.senso.core.alerts.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.kernel.error.ConflictException;
import dev.senso.kernel.id.Ids;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AlertTest {

    private static final Instant NOW = Instant.parse("2026-12-03T09:00:00Z");
    private static final UUID OWNER = Ids.newId();

    @Test
    void acknowledgeAndResolveAreIdempotentAndKeepAudit() {
        Alert alert = alert();

        assertThat(alert.acknowledge(OWNER, NOW.plusSeconds(1))).isTrue();
        assertThat(alert.getStatus()).isEqualTo(AlertStatus.ACKNOWLEDGED);
        assertThat(alert.getAcknowledgedBy()).isEqualTo(OWNER);
        assertThat(alert.getAcknowledgedAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(alert.acknowledge(OWNER, NOW.plusSeconds(2))).isFalse();

        assertThat(alert.resolve(OWNER, NOW.plusSeconds(3))).isTrue();
        assertThat(alert.getStatus()).isEqualTo(AlertStatus.RESOLVED);
        assertThat(alert.getResolvedBy()).isEqualTo(OWNER);
        assertThat(alert.resolve(OWNER, NOW.plusSeconds(4))).isFalse();
    }

    @Test
    void resolvedAlertCannotBeAcknowledged() {
        Alert alert = alert();
        alert.resolve(OWNER, NOW);

        assertThatThrownBy(() -> alert.acknowledge(OWNER, NOW)).isInstanceOf(ConflictException.class);
        assertThat(alert.getStatus()).isEqualTo(AlertStatus.RESOLVED);
    }

    @Test
    void detailsAreDefensiveAndSupportNullValues() {
        Map<String, Object> details = new LinkedHashMap<>();
        List<Object> nested = new ArrayList<>();
        nested.add(null);
        nested.add("<script>raw</script>");
        details.put("values", nested);
        details.put("nullable", null);
        Alert alert = alertWith(details);
        nested.clear();
        details.clear();

        assertThat(alert.getDetails()).containsKey("nullable");
        assertThat((List<?>) alert.getDetails().get("values"))
                .isEqualTo(java.util.Arrays.asList(null, "<script>raw</script>"));
        assertThatThrownBy(() -> alert.getDetails().put("x", 1)).isInstanceOf(UnsupportedOperationException.class);
    }

    private static Alert alert() {
        return alertWith(Map.of("metric", "temperature"));
    }

    private static Alert alertWith(Map<String, Object> details) {
        return new Alert(
                Ids.newId(),
                OWNER,
                Ids.newId(),
                Ids.newId(),
                AlertSource.GATEWAY_IDS,
                AlertSeverity.CRITICAL,
                "PHYSICAL_ANOMALY",
                "Температура -500.0 °C",
                details,
                AlertStatus.OPEN,
                "fingerprint",
                1,
                NOW,
                NOW,
                NOW);
    }
}
