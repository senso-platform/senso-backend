package dev.senso.core.devices.internal.mapping;

import dev.senso.core.devices.api.Connectivity;
import dev.senso.core.devices.api.DeviceCapability;
import dev.senso.core.devices.api.DeviceStatus;
import dev.senso.core.devices.api.DeviceView;
import dev.senso.core.devices.api.GatewayView;
import dev.senso.core.devices.internal.service.RegisteredGateway;
import dev.senso.kernel.page.CursorPage;
import dev.senso.openapi.model.DeviceCapabilityDto;
import dev.senso.openapi.model.DeviceConnectivity;
import dev.senso.openapi.model.DeviceDto;
import dev.senso.openapi.model.DeviceLifecycleStatus;
import dev.senso.openapi.model.DevicePage;
import dev.senso.openapi.model.GatewayDto;
import dev.senso.openapi.model.GatewayPage;
import dev.senso.openapi.model.GatewayRegistration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface DeviceWebMapper {

    GatewayDto toDto(GatewayView gateway);

    GatewayRegistration toDto(RegisteredGateway registration);

    GatewayPage toGatewayPage(CursorPage<GatewayView> page);

    DeviceDto toDto(DeviceView device);

    DeviceCapabilityDto toDto(DeviceCapability capability);

    DevicePage toDevicePage(CursorPage<DeviceView> page);

    DeviceStatus toStatus(DeviceLifecycleStatus status);

    Connectivity toConnectivity(DeviceConnectivity connectivity);

    default OffsetDateTime toOffsetDateTime(Instant time) {
        return time == null ? null : time.atOffset(ZoneOffset.UTC);
    }
}
