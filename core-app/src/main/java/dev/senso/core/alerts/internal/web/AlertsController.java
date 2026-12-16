package dev.senso.core.alerts.internal.web;

import dev.senso.core.alerts.api.AlertCommands;
import dev.senso.core.alerts.api.AlertFilter;
import dev.senso.core.alerts.api.AlertQueries;
import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.core.alerts.internal.mapping.AlertWebMapper;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.kernel.page.PageRequestParams;
import dev.senso.openapi.api.AlertsApi;
import dev.senso.openapi.model.AlertDto;
import dev.senso.openapi.model.AlertHistoryDto;
import dev.senso.openapi.model.AlertPage;
import dev.senso.openapi.model.AlertSeverityDto;
import dev.senso.openapi.model.AlertSourceDto;
import dev.senso.openapi.model.AlertStatusDto;
import dev.senso.openapi.model.AlertSummaryDto;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@ApiRole
@RestController
public class AlertsController implements AlertsApi {
    private final AlertQueries queries;
    private final AlertCommands commands;
    private final CurrentUserId user;
    private final AlertWebMapper mapper;

    public AlertsController(AlertQueries queries, AlertCommands commands, CurrentUserId user, AlertWebMapper mapper) {
        this.queries = queries;
        this.commands = commands;
        this.user = user;
        this.mapper = mapper;
    }

    @Override
    public ResponseEntity<AlertPage> listAlerts(
            UUID deviceId,
            UUID gatewayId,
            AlertSeverityDto severity,
            AlertStatusDto status,
            AlertSourceDto source,
            OffsetDateTime from,
            OffsetDateTime to,
            Integer limit,
            String cursor) {
        var filter = new AlertFilter(
                deviceId,
                gatewayId,
                severity == null ? null : AlertSeverity.valueOf(severity.name()),
                status == null ? null : AlertStatus.valueOf(status.name()),
                source == null ? null : AlertSource.valueOf(source.name()),
                from == null ? null : from.toInstant(),
                to == null ? null : to.toInstant());
        var page = queries.list(user.get(), filter, PageRequestParams.of(limit, cursor));
        return ResponseEntity.ok(new AlertPage()
                .items(page.items().stream().map(mapper::alert).toList())
                .nextCursor(page.nextCursor()));
    }

    @Override
    public ResponseEntity<AlertDto> getAlert(UUID id) {
        return ResponseEntity.ok(mapper.alert(queries.find(user.get(), id)));
    }

    @Override
    public ResponseEntity<AlertSummaryDto> getAlertSummary() {
        return ResponseEntity.ok(mapper.summary(queries.summary(user.get())));
    }

    @Override
    public ResponseEntity<AlertHistoryDto> getAlertHistory(UUID id) {
        var items =
                queries.history(user.get(), id).stream().map(mapper::transition).toList();
        return ResponseEntity.ok(new AlertHistoryDto().items(items));
    }

    @Override
    public ResponseEntity<AlertDto> acknowledgeAlert(UUID id) {
        return ResponseEntity.ok(mapper.alert(commands.acknowledge(user.get(), id)));
    }

    @Override
    public ResponseEntity<AlertDto> resolveAlert(UUID id) {
        return ResponseEntity.ok(mapper.alert(commands.resolve(user.get(), id)));
    }
}
