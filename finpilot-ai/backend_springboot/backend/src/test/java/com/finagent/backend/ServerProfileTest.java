package com.finagent.backend;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Every feature works outside a developer's computer, and test pages do not. */
@ActiveProfiles(value = "server", inheritProfiles = false)
class ServerProfileTest extends DatabaseTest {

    @Test
    void productEndpointsAreAvailable() throws Exception {
        for (String path : new String[]{"/api/v1/auth/csrf", "/api/v1/pending-transactions", "/api/v1/auto-approval/settings",
                "/api/v1/gmail/sync-connection", "/api/v1/intelligence/community/settings", "/api/v1/profile", "/api/v1/statements"}) {
            mvc.perform(get(path).with(as(ALICE))).andExpect(status().isOk());
        }
        jdbc.update("UPDATE app_users SET gmail_allowed = TRUE");
        mvc.perform(post("/api/v1/gmail/sync-now").with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/v1/profile")).andExpect(status().is3xxRedirection());
    }

    @Test
    void testPagesAreNot() throws Exception {
        for (String path : new String[]{"/api/v1/gmail/test/sync-now", "/pending-test.html"}) {
            mvc.perform(get(path).with(as(ALICE))).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/v1/pending-transactions/test").with(as(ALICE)).with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    void googleReturnsToTheAddressTheBrowserUsed() throws Exception {
        mvc.perform(get("/oauth2/authorization/google").header("Host", "money.example").header("X-Forwarded-Proto", "https"))
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("redirect_uri=https://money.example/login/oauth2/code/google")));
    }
}
