package dev.senso.core.identity.internal.security;

import dev.senso.core.shared.role.ApiRole;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.MappedJwtClaimSetConverter;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

@Configuration(proxyBeanMethods = false)
@ApiRole
class JwtVerificationConfiguration {

    @Bean
    JwtDecoder jwtDecoder(JwtKeyProvider keys, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(keys.getPublicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();
        MappedJwtClaimSetConverter defaults = MappedJwtClaimSetConverter.withDefaults(Map.of());
        decoder.setClaimSetConverter(claims -> {
            // Стандартный конвертер подставляет iat из exp, если iat не было в JWT.
            if (claims.get(JwtClaimNames.IAT) == null) {
                throw new BadJwtException("Missing issued-at claim");
            }
            return defaults.convert(claims);
        });
        decoder.setJwtValidator(jwt -> validate(jwt, clock.instant(), keys.getKeyId()));
        return decoder;
    }

    private static OAuth2TokenValidatorResult validate(Jwt jwt, Instant now, String keyId) {
        Instant issuedAt = jwt.getIssuedAt();
        Instant expiresAt = jwt.getExpiresAt();
        Instant notBefore = jwt.getNotBefore();
        if (keyId.equals(jwt.getHeaders().get("kid"))
                && isUuid(jwt.getSubject())
                && issuedAt != null
                && !issuedAt.isAfter(now)
                && expiresAt != null
                && expiresAt.isAfter(now)
                && Duration.between(issuedAt, expiresAt).compareTo(JwtService.ACCESS_TOKEN_TTL) <= 0
                && (notBefore == null || !notBefore.isAfter(now))) {
            return OAuth2TokenValidatorResult.success();
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }

    private static boolean isUuid(String subject) {
        if (subject == null) {
            return false;
        }
        try {
            return UUID.fromString(subject).toString().equalsIgnoreCase(subject);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
