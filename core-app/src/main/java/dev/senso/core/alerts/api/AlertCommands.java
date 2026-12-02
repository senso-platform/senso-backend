package dev.senso.core.alerts.api;

import java.util.UUID;

/** Owner actions on an alert. Repeating the same action is idempotent; an impossible transition is a conflict. */
public interface AlertCommands {

    /** OPEN or already ACKNOWLEDGED → ACKNOWLEDGED. A RESOLVED alert cannot be acknowledged. */
    AlertView acknowledge(UUID ownerId, UUID alertId);

    /** OPEN or ACKNOWLEDGED → RESOLVED. Repeating on a RESOLVED alert returns it unchanged. */
    AlertView resolve(UUID ownerId, UUID alertId);
}
