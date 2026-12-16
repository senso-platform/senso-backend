package dev.senso.core.alerts.api;

import dev.senso.kernel.page.CursorPage;
import dev.senso.kernel.page.PageRequestParams;
import java.util.List;
import java.util.UUID;

/** Запросы алертов. Идентификатор владельца берём из проверенного JWT. */
public interface AlertQueries {

    /** Чужой и отсутствующий алерт дают один и тот же ответ 404. */
    AlertView find(UUID ownerId, UUID alertId);

    /** Новые алерты первыми. Ключ курсора совпадает с сортировкой по (lastOccurredAt, id). */
    CursorPage<AlertView> list(UUID ownerId, AlertFilter filter, PageRequestParams params);

    /** История жизненного цикла от открытия до закрытия. */
    List<AlertTransition> history(UUID ownerId, UUID alertId);

    AlertSummary summary(UUID ownerId);
}
