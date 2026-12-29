package com.finagent.backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/** Test pages and sample data exist only on a developer's computer. */
@Configuration
@Profile("!local")
public class TestPagesConfig {

    @Bean
    @Order(0)
    SecurityFilterChain testPages(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/api/v1/pending-transactions/test", "/api/v1/pending-transactions/review-test",
                        "/api/v1/gmail/test/**", "/pending-test.html", "/transaction-test.html")
                .authorizeHttpRequests(auth -> auth.anyRequest().denyAll())
                .build();
    }
}
