package dev.senso.core.alerts.internal.mapping;

import dev.senso.core.alerts.api.AlertView;
import dev.senso.core.alerts.internal.domain.Alert;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface AlertMapper {

    AlertView toView(Alert alert);
}
