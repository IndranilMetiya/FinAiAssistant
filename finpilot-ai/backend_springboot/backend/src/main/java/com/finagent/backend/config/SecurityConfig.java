package com.finagent.backend.config;

import com.finagent.backend.security.AdminAuthorization;
import com.finagent.backend.security.AppSignInHandler;
import com.finagent.backend.security.AppTokenFilter;
import com.finagent.backend.security.DeviceTokenFilter;
import com.finagent.backend.service.AppSessionService;
import com.finagent.backend.service.DeviceTokenService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;

@Configuration
public class SecurityConfig {

    // Phones have no browser session. A device token can only reach this path,
    // and nothing here uses cookies, so CSRF does not apply.
    @Bean
    @Order(1)
    SecurityFilterChain deviceFilterChain(
            HttpSecurity http,
            DeviceTokenService devices
    ) throws Exception {

        return http
                .securityMatcher("/api/v1/ingest/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .addFilterBefore(new DeviceTokenFilter(devices), AuthorizationFilter.class)
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("DEVICE"))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .build();
    }

    // The app swaps its one-time code for a token. It has no session or cookie yet.
    @Bean
    @Order(1)
    SecurityFilterChain appSignInFilterChain(HttpSecurity http) throws Exception {
        return http
                .securityMatcher(PathPatternRequestMatcher.withDefaults()
                        .matcher(HttpMethod.POST, "/api/v1/app/session"))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }

    // Signed-in phone app. Only the token counts and cookies are ignored, so CSRF does not apply.
    @Bean
    @Order(2)
    SecurityFilterChain appFilterChain(HttpSecurity http, AppSessionService sessions) throws Exception {
        return http
                .securityMatcher(AppTokenFilter::hasAppToken)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .addFilterBefore(new AppTokenFilter(sessions), AuthorizationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/admin", "/api/v1/admin/**").denyAll()
                        .requestMatchers("/api/v1/**").hasRole("USER")
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .build();
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AdminAuthorization adminAuthorization,
            OAuth2AuthorizationRequestResolver
                    googleAuthorizationRequestResolver,
            @Value("${finpilot.web-url}") String webUrl,
            AppSignInHandler appSignIn
    ) throws Exception {

        var toWebsite = new SimpleUrlAuthenticationSuccessHandler(webUrl);
        toWebsite.setAlwaysUseDefaultTargetUrl(true);
        var toLogin = new SimpleUrlAuthenticationFailureHandler("/login?error");

        http
                .csrf(Customizer.withDefaults())

                .authorizeHttpRequests(auth -> auth

                        // Public endpoints
                        .requestMatchers(
                                "/",
                                "/login",
                                "/error",
                                "/api/v1/app/sign-in",
                                "/swagger-ui/**",
                                "/v3/api-docs/**"
                        )
                        .permitAll()

                        // Super Admin endpoints
                        .requestMatchers(
                                "/api/v1/admin",
                                "/api/v1/admin/**"
                        )
                        .access((authentication, context) ->
                                new AuthorizationDecision(
                                        adminAuthorization.isSuperAdmin(
                                                authentication.get()
                                        )
                                )
                        )

                        // Reading Gmail needs the administrator's permission
                        .requestMatchers(
                                "/api/v1/gmail/sync-connection",
                                "/api/v1/gmail/sync-connection/disable"
                        )
                        .authenticated()
                        .requestMatchers(
                                "/api/v1/gmail/**",
                                "/api/v1/investment-notices/**",
                                "/api/v1/intelligence/missed-alerts"
                        )
                        .access((authentication, context) ->
                                new AuthorizationDecision(
                                        adminAuthorization.hasGmailAccess(
                                                authentication.get()
                                        )
                                )
                        )

                        // All other endpoints require login
                        .anyRequest()
                        .authenticated()
                )

                .oauth2Login(oauth -> oauth

                        .authorizationEndpoint(endpoint ->
                                endpoint.authorizationRequestResolver(
                                        googleAuthorizationRequestResolver
                                )
                        )

                        .successHandler((request, response, authentication) -> {
                            appSignIn.connectGmail(request, authentication);
                            if (!appSignIn.succeeded(request, response, authentication)) {
                                toWebsite.onAuthenticationSuccess(request, response, authentication);
                            }
                        })
                        .failureHandler((request, response, error) -> {
                            if (!appSignIn.failed(request, response)) {
                                toLogin.onAuthenticationFailure(request, response, error);
                            }
                        })
                )

                .logout(logout ->
                        logout.logoutSuccessUrl("/")
                );

        return http.build();
    }
}