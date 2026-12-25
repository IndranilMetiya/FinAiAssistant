package com.finagent.backend.config;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

@Configuration
public class GoogleOAuthConfig {

    @Bean
    public OAuth2AuthorizationRequestResolver
    googleAuthorizationRequestResolver(
            ClientRegistrationRepository repository) {

        String baseUri = "/oauth2/authorization";

        var normalResolver =
                new DefaultOAuth2AuthorizationRequestResolver(
                        repository, baseUri);

        normalResolver.setAuthorizationRequestCustomizer(
                builder -> builder.additionalParameters(
                        params -> params.put(
                                "access_type", "offline"
                        )
                )
        );

        var reconnectResolver =
                new DefaultOAuth2AuthorizationRequestResolver(
                        repository, baseUri);

        reconnectResolver.setAuthorizationRequestCustomizer(
                builder -> builder.additionalParameters(params -> {
                    params.put("access_type", "offline");
                    params.put("prompt", "consent");
                })
        );

        return new OAuth2AuthorizationRequestResolver() {

            private OAuth2AuthorizationRequestResolver
            selectResolver(HttpServletRequest request) {

                return "true".equals(
                        request.getParameter("reconnect"))
                        ? reconnectResolver
                        : normalResolver;
            }

            @Override
            public OAuth2AuthorizationRequest resolve(
                    HttpServletRequest request) {

                return selectResolver(request)
                        .resolve(request);
            }

            @Override
            public OAuth2AuthorizationRequest resolve(
                    HttpServletRequest request,
                    String clientRegistrationId) {

                return selectResolver(request)
                        .resolve(request, clientRegistrationId);
            }
        };
    }
}