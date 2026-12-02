package dev.senso.core.alerts.api;

/** Lifecycle of an alert: new, acknowledged by the owner, or closed. */
public enum AlertStatus {
    OPEN,
    ACKNOWLEDGED,
    RESOLVED
}
