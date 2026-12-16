package dev.senso.core.telemetry.internal.domain;

import dev.senso.kernel.error.ValidationException;
import java.time.Duration;

public enum MeasurementResolution {
    RAW("raw", Duration.ofHours(6)),
    MINUTE("1m", Duration.ofDays(6)),
    HOUR("1h", Duration.ofDays(365));

    private final String token;
    private final Duration maxRange;

    MeasurementResolution(String token, Duration maxRange) {
        this.token = token;
        this.maxRange = maxRange;
    }

    public String token() {
        return token;
    }

    public boolean covers(Duration range) {
        return range.compareTo(maxRange) <= 0;
    }

    public static MeasurementResolution parse(String value) {
        if (value == null) {
            return RAW;
        }
        return switch (value) {
            case "raw" -> RAW;
            case "1m" -> MINUTE;
            case "1h" -> HOUR;
            default -> throw new ValidationException("Resolution must be raw, 1m or 1h");
        };
    }
}
