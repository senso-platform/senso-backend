package dev.senso.core.identity.internal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

class JwtVerificationConfigurationTest {

    private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");
    private static final String SUBJECT = UUID.randomUUID().toString();
    private static final JwtKeyProvider KEYS = new JwtKeyProvider(new JwtProperties(null, null, true));
    private static final JwtDecoder DECODER =
            new JwtVerificationConfiguration().jwtDecoder(KEYS, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void acceptsValidRs256Jwt() throws Exception {
        assertThat(DECODER.decode(token(JWSAlgorithm.RS256, KEYS.getKeyId(), claims()))
                        .getSubject())
                .isEqualTo(SUBJECT);
    }

    @Test
    void rejectsOtherAlgorithmOrKeyId() throws Exception {
        reject(token(JWSAlgorithm.RS512, KEYS.getKeyId(), claims()));
        reject(token(JWSAlgorithm.RS256, "unexpected-key", claims()));
    }

    @Test
    void rejectsMissingOrInvalidSubjectAndTimeClaims() throws Exception {
        reject(token(JWSAlgorithm.RS256, KEYS.getKeyId(), claims().subject("1-1-1-1-1")));
        reject(token(
                JWSAlgorithm.RS256,
                KEYS.getKeyId(),
                claims().issueTime(null).expirationTime(Date.from(NOW.plusSeconds(1)))));
        reject(token(JWSAlgorithm.RS256, KEYS.getKeyId(), claims().expirationTime(null)));
        reject(token(JWSAlgorithm.RS256, KEYS.getKeyId(), claims().expirationTime(Date.from(NOW))));
        reject(token(JWSAlgorithm.RS256, KEYS.getKeyId(), claims().notBeforeTime(Date.from(NOW.plusSeconds(1)))));
        reject(token(JWSAlgorithm.RS256, KEYS.getKeyId(), claims().expirationTime(Date.from(NOW.plusSeconds(901)))));
    }

    private static JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder()
                .subject(SUBJECT)
                .issueTime(Date.from(NOW))
                .expirationTime(Date.from(NOW.plusSeconds(900)));
    }

    private static String token(JWSAlgorithm algorithm, String kid, JWTClaimsSet.Builder claims) throws Exception {
        SignedJWT jwt =
                new SignedJWT(new JWSHeader.Builder(algorithm).keyID(kid).build(), claims.build());
        jwt.sign(new RSASSASigner(KEYS.getPrivateKey()));
        return jwt.serialize();
    }

    private static void reject(String token) {
        assertThatThrownBy(() -> DECODER.decode(token)).isInstanceOf(JwtException.class);
    }
}
