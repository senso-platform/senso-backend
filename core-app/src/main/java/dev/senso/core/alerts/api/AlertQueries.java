package dev.senso.core.alerts.api;

import dev.senso.kernel.page.CursorPage;
import dev.senso.kernel.page.PageRequestParams;
import java.util.UUID;

/** Read side of the alerts module. Owner ids must come from a trusted authentication context. */
public interface AlertQueries {

    /** A foreign alert is indistinguishable from a missing alert (404). */
    AlertView find(UUID ownerId, UUID alertId);

    /** Newest first; the cursor key is {@code (lastOccurredAt, id)}, matching the ORDER BY. */
    CursorPage<AlertView> list(UUID ownerId, AlertFilter filter, PageRequestParams params);

    /** Badge counters over all alerts of the owner. */
    AlertSummary summary(UUID ownerId);
}
