package dev.senso.core.alerts.internal.service;

import static dev.senso.core.support.OwnershipTestSupport.OWNER;
import static dev.senso.core.support.OwnershipTestSupport.STRANGER;
import static dev.senso.core.support.OwnershipTestSupport.assertHiddenFromStranger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.senso.core.alerts.api.AlertCommands;
import dev.senso.core.alerts.api.AlertFilter;
import dev.senso.core.alerts.api.AlertQueries;
import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.core.alerts.api.AlertSummary;
import dev.senso.core.alerts.api.AlertView;
import dev.senso.core.alerts.api.events.AlertStateChangedV1;
import dev.senso.core.alerts.internal.domain.Alert;
import dev.senso.core.alerts.internal.mapping.AlertMapper;
import dev.senso.core.alerts.internal.persistence.AlertHistoryStore;
import dev.senso.core.alerts.internal.persistence.AlertHistoryStore.HistoryAction;
import dev.senso.core.alerts.internal.persistence.AlertSummaryQuery;
import dev.senso.core.alerts.internal.repository.AlertRepository;
import dev.senso.kernel.error.ConflictException;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.ValidationException;
import dev.senso.kernel.id.Ids;
import dev.senso.kernel.page.Cursor;
import dev.senso.kernel.page.CursorPage;
import dev.senso.kernel.page.PageRequestParams;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.springframework.context.ApplicationEventPublisher;

class AlertServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-03T09:00:00Z");
    private static final UUID GATEWAY = Ids.newId();
    private static final UUID DEVICE = Ids.newId();

    private final AlertRepository alerts = mock(AlertRepository.class);
    private final AlertHistoryStore history = mock(AlertHistoryStore.class);
    private final AlertSummaryQuery summaryQuery = mock(AlertSummaryQuery.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private AlertService service;
    private Alert alert;

    @BeforeEach
    void setUp() {
        service = new AlertService(
                alerts,
                Mappers.getMapper(AlertMapper.class),
                history,
                summaryQuery,
                events,
                Clock.fixed(NOW, ZoneOffset.UTC),
                new SimpleMeterRegistry());
        alert = alert(AlertStatus.OPEN);
    }

    @Test
    void acknowledgeAndResolvePublishOneEventPerRealTransition() {
        when(alerts.lockById(alert.getId())).thenReturn(Optional.of(alert));

        AlertView acknowledged = service.acknowledge(OWNER, alert.getId());
        assertThat(acknowledged.status()).isEqualTo(AlertStatus.ACKNOWLEDGED);
        assertThat(acknowledged.acknowledgedBy()).isEqualTo(OWNER);
        verify(history).append(eq(alert.getId()), eq(OWNER), eq(HistoryAction.ACKNOWLEDGED), anyMap(), eq(NOW));
        verify(events).publishEvent(any(AlertStateChangedV1.class));

        reset(history, events);
        service.acknowledge(OWNER, alert.getId());
        verify(history, never()).append(any(), any(), any(), anyMap(), any());
        verify(events, never()).publishEvent(any());

        AlertView resolved = service.resolve(OWNER, alert.getId());
        assertThat(resolved.status()).isEqualTo(AlertStatus.RESOLVED);
        assertThat(resolved.resolvedBy()).isEqualTo(OWNER);
        verify(history).append(eq(alert.getId()), eq(OWNER), eq(HistoryAction.RESOLVED), anyMap(), eq(NOW));
    }

    @Test
    void resolvedAlertCannotBeAcknowledgedButResolveIsIdempotent() {
        when(alerts.lockById(alert.getId())).thenReturn(Optional.of(alert));
        service.resolve(OWNER, alert.getId());

        assertThatThrownBy(() -> service.acknowledge(OWNER, alert.getId())).isInstanceOf(ConflictException.class);
        assertThat(service.resolve(OWNER, alert.getId()).status()).isEqualTo(AlertStatus.RESOLVED);
    }

    @Test
    void foreignAlertIsHiddenFromStranger() {
        when(alerts.findById(alert.getId())).thenReturn(Optional.of(alert));
        when(alerts.lockById(alert.getId())).thenReturn(Optional.of(alert));

        assertHiddenFromStranger(() -> service.find(STRANGER, alert.getId()));
        assertHiddenFromStranger(() -> service.acknowledge(STRANGER, alert.getId()));
        assertHiddenFromStranger(() -> service.resolve(STRANGER, alert.getId()));
    }

    @Test
    void listUsesTheCursorOfTheLastOccurredTimeAndValidatesTheRange() {
        Alert second = alert(AlertStatus.OPEN, NOW.plusSeconds(10));
        when(alerts.findPage(
                        eq(OWNER), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                        isNull(), eq(2)))
                .thenReturn(List.of(second, alert));

        CursorPage<AlertView> page = service.list(OWNER, AlertFilter.empty(), new PageRequestParams(1, null));

        assertThat(page.items()).extracting(AlertView::id).containsExactly(second.getId());
        assertThat(Cursor.decode(page.nextCursor())).isEqualTo(new Cursor(second.getLastOccurredAt(), second.getId()));

        assertThatThrownBy(() -> service.list(
                        OWNER,
                        new AlertFilter(null, null, null, null, null, NOW, NOW.minusSeconds(1)),
                        new PageRequestParams(1, null)))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void summaryIsOwnerScopedAndRejectsMissingOwner() {
        AlertSummary summary = new AlertSummary(1, 2, 3, 1, 2, 0);
        when(summaryQuery.summarize(OWNER)).thenReturn(summary);

        assertThat(service.summary(OWNER)).isEqualTo(summary);
        assertThatThrownBy(() -> service.summary(null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.list(null, AlertFilter.empty(), new PageRequestParams(1, null)))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void interfacesAreImplementedByTheSameService() {
        assertThat(service).isInstanceOf(AlertQueries.class).isInstanceOf(AlertCommands.class);
    }

    private static Alert alert(AlertStatus status) {
        return alert(status, NOW);
    }

    private static Alert alert(AlertStatus status, Instant lastOccurredAt) {
        return new Alert(
                Ids.newId(),
                OWNER,
                GATEWAY,
                DEVICE,
                AlertSource.GATEWAY_IDS,
                AlertSeverity.CRITICAL,
                "PHYSICAL_ANOMALY",
                "Температура -500.0 °C",
                Map.of("metric", "temperature"),
                status,
                "fingerprint-" + lastOccurredAt,
                1,
                lastOccurredAt,
                lastOccurredAt,
                NOW);
    }
}
