package dev.senso.core.identity.internal.service;

import dev.senso.core.identity.api.UserInfo;
import dev.senso.core.identity.internal.domain.User;
import dev.senso.openapi.model.UserDto;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface IdentityUserMapper {

    UserInfo toInfo(User user);

    UserDto toDto(User user);

    default OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
