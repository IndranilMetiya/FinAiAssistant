package com.finagent.backend.config;

import com.finagent.backend.security.AdminAuthorization;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;

@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AdminAuthorization adminAuthorization,
            OAuth2AuthorizationRequestResolver
                    googleAuthorizationRequestResolver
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

                        .defaultSuccessUrl("http://localhost:5173/", true)
                )

                .logout(logout ->
                        logout.logoutSuccessUrl("/")
                );

        return http.build();
    }
}