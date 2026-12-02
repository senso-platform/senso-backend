package dev.senso.core.alerts.api;

/** Severity supplied by the gateway IDS. Unknown codes are kept, unknown severities are rejected. */
public enum AlertSeverity {
    INFO,
    WARNING,
    CRITICAL
}
