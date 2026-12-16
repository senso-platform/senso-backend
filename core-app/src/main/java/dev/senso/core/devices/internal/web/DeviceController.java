package dev.senso.core.devices.internal.web;

import dev.senso.core.devices.internal.mapping.DeviceWebMapper;
import dev.senso.core.devices.internal.service.DeviceFilters;
import dev.senso.core.devices.internal.service.DeviceService;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.kernel.page.PageRequestParams;
import dev.senso.openapi.api.DevicesApi;
import dev.senso.openapi.model.DeviceConnectivity;
import dev.senso.openapi.model.DeviceDto;
import dev.senso.openapi.model.DeviceLifecycleStatus;
import dev.senso.openapi.model.DevicePage;
import dev.senso.openapi.model.ResourceNameRequest;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@ApiRole
@RestController
class DeviceController implements DevicesApi {

    private final DeviceService devices;
    private final DeviceWebMapper mapper;
    private final CurrentUserId currentUser;

    DeviceController(DeviceService devices, DeviceWebMapper mapper, CurrentUserId currentUser) {
        this.devices = devices;
        this.mapper = mapper;
        this.currentUser = currentUser;
    }

    @Override
    public ResponseEntity<DeviceDto> getDevice(UUID id) {
        return ResponseEntity.ok(mapper.toDto(devices.find(currentUser.get(), id)));
    }

    @Override
    public ResponseEntity<DevicePage> listDevices(
            UUID gatewayId,
            DeviceLifecycleStatus status,
            DeviceConnectivity connectivity,
            String type,
            String q,
            Integer limit,
            String cursor) {
        var filters =
                new DeviceFilters(gatewayId, mapper.toStatus(status), mapper.toConnectivity(connectivity), type, q);
        var page = devices.listFiltered(currentUser.get(), filters, PageRequestParams.of(limit, cursor));
        return ResponseEntity.ok(mapper.toDevicePage(page));
    }

    @Override
    public ResponseEntity<DeviceDto> renameDevice(UUID id, ResourceNameRequest request) {
        return ResponseEntity.ok(mapper.toDto(devices.rename(currentUser.get(), id, request.getName())));
    }

    @Override
    public ResponseEntity<DeviceDto> approveDevice(UUID id) {
        return ResponseEntity.ok(mapper.toDto(devices.approve(currentUser.get(), id)));
    }

    @Override
    public ResponseEntity<DeviceDto> rejectDevice(UUID id) {
        return ResponseEntity.ok(mapper.toDto(devices.reject(currentUser.get(), id)));
    }

    @Override
    public ResponseEntity<DeviceDto> disableDevice(UUID id) {
        return ResponseEntity.ok(mapper.toDto(devices.disable(currentUser.get(), id)));
    }

    @Override
    public ResponseEntity<DeviceDto> enableDevice(UUID id) {
        return ResponseEntity.ok(mapper.toDto(devices.enable(currentUser.get(), id)));
    }
}
