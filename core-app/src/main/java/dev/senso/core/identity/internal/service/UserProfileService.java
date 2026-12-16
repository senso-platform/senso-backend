package dev.senso.core.identity.internal.service;

import dev.senso.core.identity.internal.domain.UserStatus;
import dev.senso.core.identity.internal.repository.UserRepository;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.openapi.model.UserDto;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserProfileService {

    private final UserRepository users;
    private final IdentityUserMapper mapper;

    public UserProfileService(UserRepository users, IdentityUserMapper mapper) {
        this.users = users;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public UserDto getProfile(UUID ownerId) {
        return users.findById(ownerId)
                .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                .map(mapper::toDto)
                .orElseThrow(() -> new NotFoundException("User not found"));
    }
}
