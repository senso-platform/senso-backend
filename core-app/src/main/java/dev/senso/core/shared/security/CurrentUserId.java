package dev.senso.core.shared.security;

import dev.senso.core.shared.role.ApiRole;
import dev.senso.kernel.error.UnauthorizedException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

@Component
@ApiRole
public class CurrentUserId implements dev.senso.kernel.security.CurrentUserId {

    @Override
    public Optional<UUID> currentUserId() {
        return currentJwt().map(Jwt::getSubject).map(UUID::fromString);
    }

    public UUID get() {
        return currentUserId().orElseThrow(() -> new UnauthorizedException("Bearer authentication is required"));
    }

    public Instant expiresAt() {
        return currentJwt()
                .map(Jwt::getExpiresAt)
                .orElseThrow(() -> new UnauthorizedException("Bearer authentication is required"));
    }

    private static Optional<Jwt> currentJwt() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken authentication
                && authentication.isAuthenticated()) {
            return Optional.of(authentication.getToken());
        }
        return Optional.empty();
    }
}
