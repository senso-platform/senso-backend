package dev.senso.core.identity.internal.web;

import dev.senso.core.identity.internal.service.UserProfileService;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.openapi.api.UsersApi;
import dev.senso.openapi.model.UserDto;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ApiRole
public class UsersController implements UsersApi {

    private final UserProfileService users;
    private final CurrentUserId currentUser;

    public UsersController(UserProfileService users, CurrentUserId currentUser) {
        this.users = users;
        this.currentUser = currentUser;
    }

    @Override
    public ResponseEntity<UserDto> getCurrentUser() {
        return ResponseEntity.ok(users.getProfile(currentUser.get()));
    }
}
