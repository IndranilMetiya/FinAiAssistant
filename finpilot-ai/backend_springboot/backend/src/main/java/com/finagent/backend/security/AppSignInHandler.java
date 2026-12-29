package com.finagent.backend.security;

import com.finagent.backend.service.AppSessionService;
import com.finagent.backend.service.AppUserService;
import com.finagent.backend.service.GmailConnectionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.Instant;

/** Finishes a Google sign-in that was started by the phone app. Browser sign-ins are left alone. */
@Component
@RequiredArgsConstructor
public class AppSignInHandler {
    private static final String REQUEST = AppSignInHandler.class.getName();
    private static final String RETURN_TO = "finpilot://signed-in?state=";

    private final AppSessionService sessions;
    private final AppUserService users;
    private final GmailConnectionService gmail;
    private final OAuth2AuthorizedClientRepository clients;

    private record Started(String challenge, String state, Instant at) implements java.io.Serializable {}

    public static void start(HttpServletRequest request, String challenge, String state) {
        request.getSession().setAttribute(REQUEST, new Started(challenge, state, Instant.now()));
    }

    /**
     * Stores the connection when the user came back from Connect Gmail, in the browser or the app.
     * An ordinary sign-in does not ask for Gmail, so an existing connection, or the choice to disconnect, stays.
     */
    public void connectGmail(HttpServletRequest request, Authentication authentication) {
        OAuth2AuthorizedClient client = clients.loadAuthorizedClient("google", authentication, request);
        if (client == null || client.getRefreshToken() == null
                || !client.getAccessToken().getScopes().contains(GmailConnectionService.GMAIL_SCOPE)
                || !(authentication.getPrincipal() instanceof OidcUser user)) return;
        users.registerOrUpdateUser(user);
        try {
            gmail.enableSync(user, client);
        } catch (ResponseStatusException ignored) {
            // This account may not use Gmail. It stays signed in without it.
        }
    }

    /** Returns false when the sign-in belongs to a browser. */
    public boolean succeeded(HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException {
        Started started = take(request);
        if (started == null || !(authentication.getPrincipal() instanceof OidcUser user)) return false;
        String owner = users.registerOrUpdateUser(user).getOwnerKey();
        // The app has its own token, so no signed-in browser session is left behind.
        request.getSession().invalidate();
        response.sendRedirect(RETURN_TO + started.state() + "&code=" + sessions.createCode(owner, started.challenge()));
        return true;
    }

    public boolean failed(HttpServletRequest request, HttpServletResponse response) throws IOException {
        Started started = take(request);
        if (started == null) return false;
        response.sendRedirect(RETURN_TO + started.state() + "&error=1");
        return true;
    }

    private static Started take(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(REQUEST) instanceof Started started)) return null;
        session.removeAttribute(REQUEST);
        return started.at().isAfter(Instant.now().minusSeconds(900)) ? started : null;
    }
}
