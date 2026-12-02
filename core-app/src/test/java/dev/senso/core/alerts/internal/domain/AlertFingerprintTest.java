package dev.senso.core.alerts.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AlertFingerprintTest {

    @Test
    void isStableAndScopedToGatewayDeviceAndCode() {
        String fingerprint = AlertFingerprint.of("gw-lab", "sensor-1", "PHYSICAL_ANOMALY");

        assertThat(fingerprint).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(AlertFingerprint.of("gw-lab", "sensor-1", "PHYSICAL_ANOMALY"))
                .isEqualTo(fingerprint);
        assertThat(AlertFingerprint.of("gw-lab", "sensor-2", "PHYSICAL_ANOMALY"))
                .isNotEqualTo(fingerprint);
        assertThat(AlertFingerprint.of("gw-other", "sensor-1", "PHYSICAL_ANOMALY"))
                .isNotEqualTo(fingerprint);
        assertThat(AlertFingerprint.of("gw-lab", "sensor-1", "SPIKE")).isNotEqualTo(fingerprint);
    }

    @Test
    void gatewayLevelEventIsADistinctSeries() {
        assertThat(AlertFingerprint.of("gw-lab", null, "SIGNATURE_INVALID"))
                .isEqualTo(AlertFingerprint.of("gw-lab", "", "SIGNATURE_INVALID"));
        assertThat(AlertFingerprint.of("gw-lab", null, "SIGNATURE_INVALID")).hasSize(64);
    }
}
