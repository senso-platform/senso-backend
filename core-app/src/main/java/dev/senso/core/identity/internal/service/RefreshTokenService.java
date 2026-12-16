package dev.senso.core.identity.internal.service;

import dev.senso.core.identity.internal.domain.RefreshToken;
import dev.senso.core.identity.internal.domain.User;
import dev.senso.core.identity.internal.domain.UserStatus;
import dev.senso.core.identity.internal.repository.RefreshTokenRepository;
import dev.senso.core.identity.internal.repository.UserRepository;
import dev.senso.kernel.id.Ids;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RefreshTokenService {

    public static final Duration TOKEN_TTL = Duration.ofDays(7);

    private static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    public RefreshTokenService(
            RefreshTokenRepository refreshTokenRepository, UserRepository users, JdbcTemplate jdbc, Clock clock) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.users = users;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public String create(UUID userId, String userAgent) {
        return createToken(userId, Ids.newId(), clock.instant(), userAgent);
    }

    @Transactional
    Optional<Rotation> rotate(String rawToken, String userAgent) {
        Optional<RefreshToken> current = lockFamily(rawToken);
        if (current.isEmpty()) {
            return Optional.empty();
        }
        RefreshToken token = current.get();
        Instant now = clock.instant();
        if (token.isRevoked()) {
            return Optional.empty();
        }
        if (token.isUsed()) {
            refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
            return Optional.empty();
        }
        if (token.isExpiredAt(now)) {
            return Optional.empty();
        }
        return users.findById(token.getUserId())
                .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                .map(user -> {
                    token.markUsed(now);
                    String next = createToken(token.getUserId(), token.getFamilyId(), now, userAgent);
                    return new Rotation(user, next);
                });
    }

    @Transactional
    void revoke(String rawToken, UUID ownerId) {
        lockFamily(rawToken)
                .filter(token -> ownerId.equals(token.getUserId()))
                .ifPresent(token -> refreshTokenRepository.revokeFamily(token.getFamilyId(), clock.instant()));
    }

    private Optional<RefreshToken> lockFamily(String rawToken) {
        if (rawToken == null || !TOKEN_FORMAT.matcher(rawToken).matches()) {
            return Optional.empty();
        }
        byte[] tokenHash = hash(rawToken);
        return refreshTokenRepository.findFamilyIdByTokenHash(tokenHash).flatMap(familyId -> {
            // Блокируем семейство до коммита, чтобы ротация и отзыв разных поколений были последовательны.
            jdbc.query(
                    "select pg_advisory_xact_lock(hashtextextended(cast(? as text), 0))", rs -> (Void) null, familyId);
            return refreshTokenRepository.findByTokenHash(tokenHash);
        });
    }

    private String createToken(UUID userId, UUID familyId, Instant now, String userAgent) {
        String rawToken = generateToken();
        RefreshToken refreshToken = new RefreshToken(
                Ids.newId(), userId, familyId, hash(rawToken), now.plus(TOKEN_TTL), now, truncateUserAgent(userAgent));
        refreshTokenRepository.save(refreshToken);
        return rawToken;
    }

    private String generateToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private byte[] hash(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to hash refresh token", e);
        }
    }

    private static String truncateUserAgent(String userAgent) {
        if (userAgent == null || userAgent.length() <= 256) {
            return userAgent;
        }
        int length = Math.min(256, userAgent.codePointCount(0, userAgent.length()));
        return userAgent.substring(0, userAgent.offsetByCodePoints(0, length));
    }

    record Rotation(User user, String refreshToken) {}
}
