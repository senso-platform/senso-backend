package dev.senso.core.identity.internal.repository;

import dev.senso.core.identity.internal.domain.RefreshToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByTokenHash(byte[] tokenHash);

    @Query("select token.familyId from RefreshToken token where token.tokenHash = :tokenHash")
    Optional<UUID> findFamilyIdByTokenHash(@Param("tokenHash") byte[] tokenHash);

    @Modifying
    @Query("""
            update RefreshToken token set token.revokedAt = :now
            where token.familyId = :familyId and token.revokedAt is null
            """)
    void revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);
}
