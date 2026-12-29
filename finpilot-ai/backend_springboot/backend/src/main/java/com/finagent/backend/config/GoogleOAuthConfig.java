package com.finagent.backend.config;

import com.finagent.backend.service.GmailConnectionService;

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

        // Signing in asks only for the name and email address.
        var normalResolver =
                new DefaultOAuth2AuthorizationRequestResolver(
                        repository, baseUri);

        // Connect Gmail is the only step that asks to read email.
        var reconnectResolver =
                new DefaultOAuth2AuthorizationRequestResolver(
                        repository, baseUri);

        reconnectResolver.setAuthorizationRequestCustomizer(
                builder -> builder
                        .scope("openid", "profile", "email",
                                GmailConnectionService.GMAIL_SCOPE)
                        .additionalParameters(params -> {
                            params.put("access_type", "offline");
                            params.put("prompt", "consent");
                        })
        );

        // The phone app always asks which Google account to use.
        var chooseResolver =
                new DefaultOAuth2AuthorizationRequestResolver(
                        repository, baseUri);

        chooseResolver.setAuthorizationRequestCustomizer(
                builder -> builder.additionalParameters(params ->
                        params.put("prompt", "select_account"))
        );

        return new OAuth2AuthorizationRequestResolver() {

            private OAuth2AuthorizationRequestResolver
            selectResolver(HttpServletRequest request) {

                if ("true".equals(request.getParameter("choose"))) {
                    return chooseResolver;
                }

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