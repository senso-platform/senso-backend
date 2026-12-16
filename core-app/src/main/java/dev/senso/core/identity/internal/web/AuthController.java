package dev.senso.core.identity.internal.web;

import dev.senso.core.identity.internal.domain.User;
import dev.senso.core.identity.internal.service.AuthenticationService;
import dev.senso.core.identity.internal.service.IdentityUserMapper;
import dev.senso.core.identity.internal.service.LoginResult;
import dev.senso.core.identity.internal.service.RefreshTokenService;
import dev.senso.core.identity.internal.service.RegistrationService;
import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.shared.security.CurrentUserId;
import dev.senso.core.shared.web.ApiPathConfig;
import dev.senso.kernel.error.UnauthorizedException;
import dev.senso.openapi.api.AuthApi;
import dev.senso.openapi.model.LoginRequest;
import dev.senso.openapi.model.LoginResponse;
import dev.senso.openapi.model.RegisterRequest;
import dev.senso.openapi.model.UserDto;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;

@RestController
@ApiRole
public class AuthController implements AuthApi {

    private static final String COOKIE_NAME = "refresh_token";

    private final RegistrationService registrationService;
    private final AuthenticationService authenticationService;
    private final IdentityUserMapper mapper;
    private final CurrentUserId currentUser;
    private final HttpServletRequest request;

    public AuthController(
            RegistrationService registrationService,
            AuthenticationService authenticationService,
            IdentityUserMapper mapper,
            CurrentUserId currentUser,
            HttpServletRequest request) {
        this.registrationService = registrationService;
        this.authenticationService = authenticationService;
        this.mapper = mapper;
        this.currentUser = currentUser;
        this.request = request;
    }

    @Override
    public ResponseEntity<UserDto> register(RegisterRequest request) {

        User user = registrationService.register(request.getEmail(), request.getDisplayName(), request.getPassword());

        return ResponseEntity.status(201).body(mapper.toDto(user));
    }

    @Override
    public ResponseEntity<LoginResponse> login(LoginRequest request) {

        return loginResponse(authenticationService.login(request.getEmail(), request.getPassword(), userAgent()));
    }

    @Override
    public ResponseEntity<LoginResponse> refresh() {
        LoginResult result = authenticationService
                .refresh(refreshToken(), userAgent())
                .orElseThrow(() -> new UnauthorizedException("Invalid refresh token"));
        return loginResponse(result);
    }

    @Override
    public ResponseEntity<Void> logout() {
        authenticationService.logout(refreshToken(), currentUser.get());
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, refreshCookie("", Duration.ZERO).toString())
                .build();
    }

    private static ResponseEntity<LoginResponse> loginResponse(LoginResult result) {
        LoginResponse response = new LoginResponse()
                .accessToken(result.accessToken())
                .tokenType(LoginResponse.TokenTypeEnum.BEARER)
                .expiresInSeconds(LoginResponse.ExpiresInSecondsEnum.NUMBER_900);

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(
                        HttpHeaders.SET_COOKIE,
                        refreshCookie(result.refreshToken(), RefreshTokenService.TOKEN_TTL)
                                .toString())
                .body(response);
    }

    private static ResponseCookie refreshCookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Strict")
                .path(ApiPathConfig.API_PREFIX + "/auth")
                .maxAge(maxAge)
                .build();
    }

    private String refreshToken() {
        Cookie cookie = WebUtils.getCookie(request, COOKIE_NAME);
        return cookie == null ? null : cookie.getValue();
    }

    private String userAgent() {
        return request.getHeader(HttpHeaders.USER_AGENT);
    }
}
