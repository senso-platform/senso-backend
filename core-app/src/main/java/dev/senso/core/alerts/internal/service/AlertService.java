package dev.senso.core.alerts.internal.service;

import dev.senso.core.alerts.api.AlertCommands;
import dev.senso.core.alerts.api.AlertFilter;
import dev.senso.core.alerts.api.AlertQueries;
import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.core.alerts.api.AlertSummary;
import dev.senso.core.alerts.api.AlertTransition;
import dev.senso.core.alerts.api.AlertView;
import dev.senso.core.alerts.api.events.AlertStateChangedV1;
import dev.senso.core.alerts.internal.domain.Alert;
import dev.senso.core.alerts.internal.mapping.AlertMapper;
import dev.senso.core.alerts.internal.persistence.AlertHistoryStore;
import dev.senso.core.alerts.internal.persistence.AlertHistoryStore.HistoryAction;
import dev.senso.core.alerts.internal.persistence.AlertSummaryQuery;
import dev.senso.core.alerts.internal.repository.AlertRepository;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.ValidationException;
import dev.senso.kernel.page.Cursor;
import dev.senso.kernel.page.CursorPage;
import dev.senso.kernel.page.PageRequestParams;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Чтение и смена состояния алертов. Проверяем владельца в сервисе, включая чтение истории.
 * Чужой и отсутствующий алерт дают одинаковый ответ ({@link NotFoundException} → 404).
 */
@Service
public class AlertService implements AlertQueries, AlertCommands {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);
    private static final String CHANGED = "alerts.state_changed";

    private final AlertRepository alerts;
    private final AlertMapper mapper;
    private final AlertHistoryStore history;
    private final AlertSummaryQuery summaryQuery;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final Counter acknowledgedCounter;
    private final Counter resolvedCounter;

    public AlertService(
            AlertRepository alerts,
            AlertMapper mapper,
            AlertHistoryStore history,
            AlertSummaryQuery summaryQuery,
            ApplicationEventPublisher events,
            Clock clock,
            MeterRegistry meters) {
        this.alerts = alerts;
        this.mapper = mapper;
        this.history = history;
        this.summaryQuery = summaryQuery;
        this.events = events;
        this.clock = clock;
        this.acknowledgedCounter = changedCounter(meters, "acknowledged");
        this.resolvedCounter = changedCounter(meters, "resolved");
        Gauge.builder("alerts.open", alerts, repository -> repository.countByStatusNot(AlertStatus.RESOLVED))
                .description("Alerts that are not resolved")
                .register(meters);
    }

    @Override
    @Transactional(readOnly = true)
    public AlertView find(UUID ownerId, UUID alertId) {
        return mapper.toView(owned(ownerId, alertId));
    }

    @Override
    @Transactional(readOnly = true)
    public CursorPage<AlertView> list(UUID ownerId, AlertFilter filter, PageRequestParams params) {
        if (ownerId == null) {
            throw new NotFoundException("User not found");
        }
        AlertFilter applied = filter == null ? AlertFilter.empty() : filter;
        if (applied.from() != null && applied.to() != null && applied.from().isAfter(applied.to())) {
            throw new ValidationException("from must not be after to");
        }
        Cursor cursor = params.decodeCursor();
        var rows = alerts.findPage(
                ownerId,
                applied.deviceId(),
                applied.gatewayId(),
                name(applied.severity()),
                name(applied.status()),
                name(applied.source()),
                applied.from(),
                applied.to(),
                cursor == null ? null : cursor.timestamp(),
                cursor == null ? null : cursor.id(),
                params.fetchSize());
        return CursorPage.of(
                rows.stream().map(mapper::toView).toList(),
                params.limit(),
                row -> new Cursor(row.lastOccurredAt(), row.id()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<AlertTransition> history(UUID ownerId, UUID alertId) {
        return history.list(owned(ownerId, alertId).getId());
    }

    @Override
    @Transactional(readOnly = true)
    public AlertSummary summary(UUID ownerId) {
        if (ownerId == null) {
            throw new NotFoundException("User not found");
        }
        return summaryQuery.summarize(ownerId);
    }

    @Override
    @Transactional
    public AlertView acknowledge(UUID ownerId, UUID alertId) {
        return transition(ownerId, alertId, true);
    }

    @Override
    @Transactional
    public AlertView resolve(UUID ownerId, UUID alertId) {
        return transition(ownerId, alertId, false);
    }

    private AlertView transition(UUID ownerId, UUID alertId, boolean acknowledge) {
        Alert alert = lockedOwned(ownerId, alertId);
        AlertStatus previous = alert.getStatus();
        Instant now = clock.instant();
        boolean changed = acknowledge ? alert.acknowledge(ownerId, now) : alert.resolve(ownerId, now);
        if (!changed) {
            return mapper.toView(alert);
        }
        history.append(
                alert.getId(),
                ownerId,
                acknowledge ? HistoryAction.ACKNOWLEDGED : HistoryAction.RESOLVED,
                Map.of(
                        "previousStatus",
                        previous.name(),
                        "status",
                        alert.getStatus().name()),
                now);
        events.publishEvent(new AlertStateChangedV1(
                alert.getId(),
                alert.getOwnerId(),
                alert.getGatewayId(),
                alert.getDeviceId(),
                alert.getSeverity().name(),
                alert.getCode(),
                alert.getStatus().name(),
                previous.name(),
                now));
        (acknowledge ? acknowledgedCounter : resolvedCounter).increment();
        try (var userMdc = MDC.putCloseable("userId", ownerId.toString());
                var alertMdc = MDC.putCloseable("alertId", alert.getId().toString())) {
            log.info("Alert status changed from {} to {}", previous, alert.getStatus());
        }
        return mapper.toView(alert);
    }

    private Alert owned(UUID ownerId, UUID alertId) {
        if (ownerId == null || alertId == null) {
            throw new NotFoundException("Alert not found");
        }
        Alert alert = alerts.findById(alertId).orElseThrow(() -> new NotFoundException("Alert not found"));
        requireOwner(ownerId, alert);
        return alert;
    }

    private Alert lockedOwned(UUID ownerId, UUID alertId) {
        if (ownerId == null || alertId == null) {
            throw new NotFoundException("Alert not found");
        }
        Alert alert = alerts.lockById(alertId).orElseThrow(() -> new NotFoundException("Alert not found"));
        requireOwner(ownerId, alert);
        return alert;
    }

    private static void requireOwner(UUID ownerId, Alert alert) {
        if (!alert.getOwnerId().equals(ownerId)) {
            throw new NotFoundException("Alert not found");
        }
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static Counter changedCounter(MeterRegistry meters, String status) {
        return Counter.builder(CHANGED)
                .description("Alert lifecycle transitions")
                .tag("status", status)
                .register(meters);
    }
}
