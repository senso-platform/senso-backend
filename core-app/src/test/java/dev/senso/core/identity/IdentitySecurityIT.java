package dev.senso.core.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import dev.senso.core.IntegrationTestBase;
import dev.senso.kernel.error.ProblemTypes;
import dev.senso.openapi.model.LoginRequest;
import dev.senso.openapi.model.LoginResponse;
import dev.senso.openapi.model.RegisterRequest;
import dev.senso.openapi.model.UserDto;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;

@ActiveProfiles("api")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentitySecurityIT extends IntegrationTestBase {

    private static final String AUTH = "/api/v1/auth";
    private static final String PASSWORD = "known-test-password";

    @LocalServerPort
    int port;

    @Test
    void profileUsesTheAuthenticatedSubjectAndJwksContainsOnlyThePublicKey() throws Exception {
        UserDto owner = register();
        UserDto other = register();
        LoginResponse login = login(other).getBody();
        assertThat(login).isNotNull();

        String jwks = client().get().uri("/.well-known/jwks.json").retrieve().body(String.class);
        SignedJWT jwt = SignedJWT.parse(login.getAccessToken());
        JWKSet keys = JWKSet.parse(jwks);
        assertThat(keys.getKeys()).hasSize(1);
        RSAKey key = (RSAKey) keys.getKeyByKeyId(jwt.getHeader().getKeyID());
        assertThat(key).isNotNull();
        assertThat(key.isPrivate()).isFalse();
        assertThat(key.getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(jwt.verify(new RSASSAVerifier(key))).isTrue();

        UserDto actual = client().get()
                .uri("/api/v1/users/me?userId={id}", owner.getId())
                .headers(headers -> headers.setBearerAuth(login.getAccessToken()))
                .retrieve()
                .body(UserDto.class);
        assertThat(actual).isNotNull();
        assertThat(actual.getId()).isEqualTo(other.getId()).isNotEqualTo(owner.getId());
        assertThat(actual.getEmail()).isEqualTo(other.getEmail());
        assertThat(actual.getRoles()).containsExactly(UserDto.RolesEnum.USER);
    }

    @Test
    void protectedRequestReturnsProblemDetailsEvenForEventStreamAccept() {
        client().get()
                .uri("/api/v1/users/me")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .header("X-Trace-Id", "identity-security-test")
                .exchange((request, response) -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(401);
                    assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE))
                            .isEqualTo("Bearer");
                    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
                    ProblemDetail problem = response.bodyTo(ProblemDetail.class);
                    assertThat(problem).isNotNull();
                    assertThat(problem.getType().toString()).isEqualTo(ProblemTypes.UNAUTHORIZED);
                    assertThat(problem.getProperties()).containsEntry("traceId", "identity-security-test");
                    return null;
                });
    }

    @Test
    void replayRevokesTheRotatedCookieButLeavesOtherSessionsIntact() {
        UserDto user = register();
        String original = cookie(login(user));
        String otherSession = cookie(login(user));
        assertThat(original).contains("Path=/api/v1/auth", "Max-Age=604800", "Secure", "HttpOnly", "SameSite=Strict");

        String rotated = cookie(refreshRequest(original)
                .header(HttpHeaders.AUTHORIZATION, "Bearer expired-client-token")
                .retrieve()
                .toEntity(LoginResponse.class));
        assertThat(cookieValue(rotated)).isNotEqualTo(cookieValue(original));
        assertThat(refreshStatus(original)).isEqualTo(401);
        assertThat(refreshStatus(rotated)).isEqualTo(401);
        assertThat(refreshStatus(otherSession)).isEqualTo(200);
    }

    @Test
    void logoutRequiresBearerAndCannotRevokeAnotherUsersFamily() {
        ResponseEntity<LoginResponse> owner = login(register());
        ResponseEntity<LoginResponse> other = login(register());
        String ownerCookie = cookie(owner);
        int unauthenticated = logoutRequest(ownerCookie)
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(unauthenticated).isEqualTo(401);

        logoutRequest(ownerCookie)
                .headers(headers -> headers.setBearerAuth(other.getBody().getAccessToken()))
                .retrieve()
                .toBodilessEntity();
        String rotated = cookie(refreshRequest(ownerCookie).retrieve().toEntity(LoginResponse.class));

        ResponseEntity<Void> logout = logoutRequest(rotated)
                .headers(headers -> headers.setBearerAuth(owner.getBody().getAccessToken()))
                .retrieve()
                .toBodilessEntity();
        assertThat(logout.getStatusCode().value()).isEqualTo(204);
        assertThat(cookie(logout))
                .contains("refresh_token=;", "Path=/api/v1/auth", "Max-Age=0", "Secure", "HttpOnly", "SameSite=Strict");
        assertThat(refreshStatus(rotated)).isEqualTo(401);
    }

    @Test
    void concurrentRotationHasOneSuccessAndThenOneReplay() throws Exception {
        String original = cookie(login(register()));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> refreshStatus(original));
            var second = executor.submit(() -> refreshStatus(original));
            assertThat(new Integer[] {first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)})
                    .containsExactlyInAnyOrder(200, 401);
        }
    }

    private UserDto register() {
        return client().post()
                .uri(AUTH + "/register")
                .body(new RegisterRequest(UUID.randomUUID() + "@example.com", "Test user", PASSWORD))
                .retrieve()
                .body(UserDto.class);
    }

    private ResponseEntity<LoginResponse> login(UserDto user) {
        return client().post()
                .uri(AUTH + "/login")
                .body(new LoginRequest(user.getEmail(), PASSWORD))
                .retrieve()
                .toEntity(LoginResponse.class);
    }

    private int refreshStatus(String cookie) {
        return refreshRequest(cookie)
                .exchange((request, response) -> response.getStatusCode().value());
    }

    private RestClient.RequestBodySpec refreshRequest(String cookie) {
        return client().post().uri(AUTH + "/refresh").header(HttpHeaders.COOKIE, cookieValue(cookie));
    }

    private RestClient.RequestBodySpec logoutRequest(String cookie) {
        return client().post().uri(AUTH + "/logout").header(HttpHeaders.COOKIE, cookieValue(cookie));
    }

    private RestClient client() {
        return RestClient.create("http://localhost:" + port);
    }

    private static String cookie(ResponseEntity<?> response) {
        return response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
    }

    private static String cookieValue(String cookie) {
        return cookie.substring(0, cookie.indexOf(';'));
    }
}
