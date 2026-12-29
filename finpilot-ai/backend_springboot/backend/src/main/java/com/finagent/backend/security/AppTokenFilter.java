package com.finagent.backend.security;

import com.finagent.backend.service.AppSessionService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;

/**
 * Turns an app token into the same Google user a browser session has, so every controller works unchanged.
 * Not a Spring bean on purpose: it must run only in the app filter chain.
 */
@RequiredArgsConstructor
public class AppTokenFilter extends OncePerRequestFilter {
    private final AppSessionService sessions;

    public static boolean hasAppToken(HttpServletRequest request) {
        return token(request) != null;
    }

    public static String token(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header != null && header.startsWith("Bearer " + AppSessionService.PREFIX) ? header.substring(7).strip() : null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var found = sessions.authenticate(token(request));
        if (found.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        var account = found.get();
        int split = account.ownerKey().indexOf('|');
        var claims = OidcIdToken.withTokenValue("app")
                .issuer(account.ownerKey().substring(0, split)).subject(account.ownerKey().substring(split + 1))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300))
                .claim("email", account.email());
        if (account.name() != null) claims.claim("name", account.name());
        if (account.picture() != null) claims.claim("picture", account.picture());
        var authorities = AuthorityUtils.createAuthorityList("ROLE_USER");
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new OAuth2AuthenticationToken(
                new DefaultOidcUser(authorities, claims.build()), authorities, "google"));
        SecurityContextHolder.setContext(context);
        chain.doFilter(request, response);
    }
}
