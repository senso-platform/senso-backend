package dev.senso.core.devices.internal.web;

import dev.senso.core.devices.internal.mapping.DeviceWebMapper;
import dev.senso.core.devices.internal.service.GatewayService;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.core.shared.web.ApiPathConfig;
import dev.senso.kernel.page.PageRequestParams;
import dev.senso.openapi.api.GatewaysApi;
import dev.senso.openapi.model.GatewayDto;
import dev.senso.openapi.model.GatewayPage;
import dev.senso.openapi.model.GatewayRegistration;
import dev.senso.openapi.model.ResourceNameRequest;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@ApiRole
@RestController
class GatewayController implements GatewaysApi {

    private final GatewayService gateways;
    private final DeviceWebMapper mapper;
    private final CurrentUserId currentUser;

    GatewayController(GatewayService gateways, DeviceWebMapper mapper, CurrentUserId currentUser) {
        this.gateways = gateways;
        this.mapper = mapper;
        this.currentUser = currentUser;
    }

    @Override
    public ResponseEntity<GatewayRegistration> createGateway(ResourceNameRequest request, UUID idempotencyKey) {
        var registered = gateways.create(currentUser.get(), request.getName(), idempotencyKey);
        URI location = URI.create(
                ApiPathConfig.API_PREFIX + "/gateways/" + registered.gateway().id());
        return ResponseEntity.created(location)
                .cacheControl(CacheControl.noStore())
                .body(mapper.toDto(registered));
    }

    @Override
    public ResponseEntity<GatewayDto> getGateway(UUID id) {
        return ResponseEntity.ok(mapper.toDto(gateways.find(currentUser.get(), id)));
    }

    @Override
    public ResponseEntity<GatewayPage> listGateways(Integer limit, String cursor) {
        return ResponseEntity.ok(
                mapper.toGatewayPage(gateways.list(currentUser.get(), PageRequestParams.of(limit, cursor))));
    }

    @Override
    public ResponseEntity<GatewayDto> renameGateway(UUID id, ResourceNameRequest request) {
        return ResponseEntity.ok(mapper.toDto(gateways.rename(currentUser.get(), id, request.getName())));
    }
}
