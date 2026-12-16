package dev.senso.core.alerts.internal.mapping;

import dev.senso.core.alerts.api.AlertSummary;
import dev.senso.core.alerts.api.AlertTransition;
import dev.senso.core.alerts.api.AlertView;
import dev.senso.openapi.model.AlertDto;
import dev.senso.openapi.model.AlertSummaryDto;
import dev.senso.openapi.model.AlertTransitionDto;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface AlertWebMapper {
    AlertDto alert(AlertView view);

    AlertTransitionDto transition(AlertTransition item);

    @Mapping(target = "unresolved", expression = "java(summary.unresolved())")
    AlertSummaryDto summary(AlertSummary summary);

    default OffsetDateTime utc(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }
}
