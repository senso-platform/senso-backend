package dev.senso.core.alerts.internal.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Stable deduplication key of an alert: {@code sha256(gateway | device | code)}. External ids are used instead of
 * platform UUIDs so that the fingerprint survives a device being discovered after the first alert. A gateway-level
 * event ({@code deviceId == null}) is a distinct series.
 */
public final class AlertFingerprint {

    /** Unit separator: cannot appear in the external id/code patterns. */
    private static final char SEPARATOR = '\u001f';

    private AlertFingerprint() {}

    public static String of(String gatewayExternalId, String deviceExternalId, String code) {
        Objects.requireNonNull(gatewayExternalId, "gatewayExternalId");
        Objects.requireNonNull(code, "code");
        String canonical =
                gatewayExternalId + SEPARATOR + (deviceExternalId == null ? "" : deviceExternalId) + SEPARATOR + code;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JVM", e);
        }
    }
}
