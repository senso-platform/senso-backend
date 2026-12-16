package dev.senso.core.shared.security;

import dev.senso.core.shared.role.ApiRole;
import dev.senso.core.shared.web.ApiPathConfig;
import dev.senso.kernel.error.ForbiddenException;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.error.UnauthorizedException;
import dev.senso.openapi.api.AuthApi;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = Type.SERVLET)
class ApiSecurityConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = Type.SERVLET)
    @ApiRole
    static class BearerApi {

        @Bean
        @Order(1)
        SecurityFilterChain bearerApi(
                HttpSecurity http, @Qualifier("handlerExceptionResolver") HandlerExceptionResolver problems)
                throws Exception {
            var paths = PathPatternRequestMatcher.withDefaults();
            String api = ApiPathConfig.API_PREFIX;
            var bearerApi =
                    new AndRequestMatcher(paths.matcher(api + "/**"), new NegatedRequestMatcher(publicAuthPosts()));

            AuthenticationEntryPoint unauthorized = (request, response, failure) -> {
                String challenge =
                        failure instanceof OAuth2AuthenticationException ? "Bearer error=\"invalid_token\"" : "Bearer";
                response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
                response.setStatus(401);
                problems.resolveException(
                        request, response, null, new UnauthorizedException("Bearer authentication failed"));
            };
            AccessDeniedHandler forbidden = (request, response, failure) -> {
                response.setStatus(403);
                problems.resolveException(request, response, null, new ForbiddenException("Access is denied"));
            };

            JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
            roles.setAuthoritiesClaimName("roles");
            roles.setAuthorityPrefix("ROLE_");
            JwtAuthenticationConverter authentication = new JwtAuthenticationConverter();
            authentication.setJwtGrantedAuthoritiesConverter(roles);

            return stateless(http)
                    .securityMatcher(bearerApi)
                    .securityContext(context ->
                            context.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                    .authorizeHttpRequests(
                            rules -> rules.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)
                                    .permitAll()
                                    .anyRequest()
                                    .authenticated())
                    .exceptionHandling(errors ->
                            errors.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                    .oauth2ResourceServer(server -> server.authenticationEntryPoint(unauthorized)
                            .accessDeniedHandler(forbidden)
                            .jwt(jwt -> jwt.jwtAuthenticationConverter(authentication)))
                    .build();
        }
    }

    @Bean
    SecurityFilterChain publicEndpoints(
            HttpSecurity http, @Qualifier("handlerExceptionResolver") HandlerExceptionResolver problems)
            throws Exception {
        AuthenticationEntryPoint notFound = (request, response, failure) -> {
            response.setStatus(404);
            problems.resolveException(request, response, null, new NotFoundException("Resource not found"));
        };
        return stateless(http)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(notFound)
                        .accessDeniedHandler(
                                (request, response, failure) -> notFound.commence(request, response, null)))
                .authorizeHttpRequests(rules -> rules.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)
                        .permitAll()
                        .requestMatchers(publicAuthPosts())
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/internal/mqtt-auth/**")
                        .permitAll()
                        .requestMatchers("/.well-known/jwks.json")
                        .permitAll()
                        .requestMatchers(
                                "/actuator",
                                "/actuator/health/**",
                                "/actuator/info",
                                "/actuator/prometheus",
                                "/actuator/modulith")
                        .permitAll()
                        .anyRequest()
                        .denyAll())
                .build();
    }

    private static OrRequestMatcher publicAuthPosts() {
        var paths = PathPatternRequestMatcher.withDefaults();
        String api = ApiPathConfig.API_PREFIX;
        return new OrRequestMatcher(
                paths.matcher(HttpMethod.POST, api + AuthApi.PATH_REGISTER),
                paths.matcher(HttpMethod.POST, api + AuthApi.PATH_LOGIN),
                paths.matcher(HttpMethod.POST, api + AuthApi.PATH_REFRESH));
    }

    private static HttpSecurity stateless(HttpSecurity http) {
        // Refresh-cookie ограничена путём auth и SameSite=Strict. Остальной REST использует Bearer.
        return http.csrf(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
    }
}
