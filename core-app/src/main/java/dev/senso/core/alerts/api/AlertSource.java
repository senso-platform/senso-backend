package dev.senso.core.alerts.api;

/** Where an alert came from. Only {@link #GATEWAY_IDS} is produced today; the rest is reserved by the ADR. */
public enum AlertSource {
    GATEWAY_IDS,
    SYSTEM,
    SERVER_RULE
}
