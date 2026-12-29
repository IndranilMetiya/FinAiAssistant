package com.finagent.backend;

import com.finagent.backend.client.GoogleTokenClient;
import com.finagent.backend.security.AppSignInHandler;
import com.finagent.backend.service.GmailConnectionService;
import com.finagent.backend.service.GmailSyncService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GmailAccessTest extends DatabaseTest {
    private static final String ADMIN = "https://accounts.google.com|admin";

    @Autowired AppSignInHandler signIn;
    @Autowired GmailSyncService sync;
    @Autowired ClientRegistrationRepository registrations;
    @Autowired OAuth2AuthorizedClientRepository clients;
    @MockitoBean GoogleTokenClient google;

    @BeforeEach
    void addAdmin() {
        jdbc.update("""
                INSERT INTO app_users (owner_key, email, name, role, created_at, last_seen_at)
                VALUES (?, 'admin@example.com', 'Admin', 'SUPER_ADMIN', NOW(), NOW())
                """, ADMIN);
    }

    private long id(String owner) {
        return jdbc.queryForObject("SELECT id FROM app_users WHERE owner_key = ?", Long.class, owner);
    }

    private ResultActions access(String actor, String target, boolean allowed) throws Exception {
        return mvc.perform(post("/api/v1/admin/gmail-access?userId=" + id(target) + "&allowed=" + allowed)
                .with(as(actor)).with(csrf()));
    }

    /** What happens when Google sends this person back, with or without Gmail permission. */
    private void returnFromGoogle(String owner, String... scopes) {
        String subject = owner.substring(owner.indexOf('|') + 1);
        Instant now = Instant.now();
        var token = new OidcIdToken("t", now, now.plusSeconds(600), Map.of("iss", "https://accounts.google.com",
                "sub", subject, "email", subject + "@example.com", "name", "Test"));
        var user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("ROLE_USER"), token);
        var authentication = new OAuth2AuthenticationToken(user, user.getAuthorities(), "google");
        var request = new MockHttpServletRequest();
        clients.saveAuthorizedClient(new OAuth2AuthorizedClient(registrations.findByRegistrationId("google"), subject,
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "a", now, now.plusSeconds(600), Set.of(scopes)),
                new OAuth2RefreshToken("r", now)), authentication, request, new MockHttpServletResponse());
        signIn.connectGmail(request, authentication);
    }

    private boolean connected(String owner) {
        return count("gmail_connections WHERE user_id = ?", id(owner)) == 1;
    }

    @Test
    void onlyConnectGmailAsksGoogleToReadEmail() throws Exception {
        for (String path : new String[]{"/oauth2/authorization/google", "/oauth2/authorization/google?choose=true"}) {
            mvc.perform(get(path)).andExpect(header().string("Location", containsString("scope=openid%20profile%20email&")))
                    .andExpect(header().string("Location", not(containsString("gmail"))));
        }
        mvc.perform(get("/oauth2/authorization/google?reconnect=true"))
                .andExpect(header().string("Location", containsString("gmail.readonly")))
                .andExpect(header().string("Location", containsString("access_type=offline")))
                .andExpect(header().string("Location", containsString("prompt=consent")));
    }

    @Test
    void gmailNeedsTheAdministratorsPermission() throws Exception {
        mvc.perform(get("/api/v1/auth/me").with(as(ALICE))).andExpect(jsonPath("$.data.gmailAccess").value(false));
        mvc.perform(get("/api/v1/auth/me").with(as(ADMIN))).andExpect(jsonPath("$.data.gmailAccess").value(true));
        returnFromGoogle(ALICE, "openid", GmailConnectionService.GMAIL_SCOPE);
        assertThat(connected(ALICE)).isFalse();
        mvc.perform(post("/api/v1/gmail/sync-now").with(as(ALICE)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/gmail/messages").with(as(ALICE))).andExpect(status().isForbidden());

        access(ALICE, ALICE, true).andExpect(status().isForbidden());
        access(ADMIN, ALICE, true).andExpect(status().isOk());

        mvc.perform(get("/api/v1/auth/me").with(as(ALICE))).andExpect(jsonPath("$.data.gmailAccess").value(true));
        mvc.perform(get("/api/v1/auth/me").with(as(BOB))).andExpect(jsonPath("$.data.gmailAccess").value(false));
        // Signing in again does not connect anything by itself.
        returnFromGoogle(ALICE, "openid");
        assertThat(connected(ALICE)).isFalse();
        returnFromGoogle(ALICE, "openid", GmailConnectionService.GMAIL_SCOPE);
        assertThat(connected(ALICE)).isTrue();
        mvc.perform(get("/api/v1/admin/users").with(as(ADMIN)))
                .andExpect(jsonPath("$.data.content[0].gmailAccess").value(true))
                .andExpect(jsonPath("$.data.content[0].gmailConnected").value(true))
                .andExpect(jsonPath("$.data.content[1].gmailAccess").value(false));
        // A later ordinary sign-in leaves the connection alone.
        returnFromGoogle(ALICE, "openid");
        assertThat(connected(ALICE)).isTrue();
    }

    @Test
    void removingAccessStopsSyncAndKeepsTransactions() throws Exception {
        transaction(ALICE, "640", "DEBIT", "GROCERIES", "2026-12-20 18:30");
        access(ADMIN, ALICE, true);
        returnFromGoogle(ALICE, "openid", GmailConnectionService.GMAIL_SCOPE);
        assertThat(sync.getEnabledUsers()).containsExactly(id(ALICE));

        access(ADMIN, ALICE, false).andExpect(status().isOk());
        access(ADMIN, ALICE, false).andExpect(status().isOk());

        assertThat(sync.getEnabledUsers()).isEmpty();
        assertThat(count("transactions WHERE owner_key = ?", ALICE)).isEqualTo(1);
        assertThat(count("admin_audit_logs WHERE grant_type = 'GMAIL' AND target_user_id = ?", id(ALICE))).isEqualTo(2);
        returnFromGoogle(ALICE, "openid", GmailConnectionService.GMAIL_SCOPE);
        assertThat(connected(ALICE)).isFalse();
        access(ADMIN, ADMIN, false).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/admin/gmail-access?userId=999999&allowed=true").with(as(ADMIN)).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void improvingDetailsUsesTheStoredConnection() throws Exception {
        for (String path : new String[]{"/api/v1/pending-transactions/recover", "/api/v1/intelligence/history/analyze",
                "/api/v1/intelligence/investments/analyze"}) {
            mvc.perform(post(path).with(as(ALICE)).with(csrf())).andExpect(status().isConflict());
        }
        access(ADMIN, ALICE, true);
        returnFromGoogle(ALICE, "openid", GmailConnectionService.GMAIL_SCOPE);
        org.mockito.Mockito.when(google.refreshAccessToken("r"))
                .thenReturn(new GoogleTokenClient.RefreshResult("fresh", null));
        for (String path : new String[]{"/api/v1/pending-transactions/recover", "/api/v1/intelligence/history/analyze",
                "/api/v1/intelligence/investments/analyze"}) {
            mvc.perform(post(path).with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        }
        org.mockito.Mockito.verify(google, org.mockito.Mockito.times(3)).refreshAccessToken("r");
    }
}
