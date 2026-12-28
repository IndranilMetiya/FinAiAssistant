package com.finagent.backend.config;

import com.finagent.backend.security.AdminAuthorization;
import com.finagent.backend.security.DeviceTokenFilter;
import com.finagent.backend.service.DeviceTokenService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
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

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AdminAuthorization adminAuthorization,
            OAuth2AuthorizationRequestResolver
                    googleAuthorizationRequestResolver,
            @Value("${finpilot.web-url}") String webUrl
    ) throws Exception {

        http
                .csrf(Customizer.withDefaults())

                .authorizeHttpRequests(auth -> auth

                        // Public endpoints
                        .requestMatchers(
                                "/",
                                "/login",
                                "/error",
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

                        .defaultSuccessUrl(webUrl, true)
                )

                .logout(logout ->
                        logout.logoutSuccessUrl("/")
                );

        return http.build();
    }
}