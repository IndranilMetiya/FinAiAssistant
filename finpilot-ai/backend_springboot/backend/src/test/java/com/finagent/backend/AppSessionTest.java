package com.finagent.backend;

import com.finagent.backend.security.Hashes;
import com.finagent.backend.service.AppSessionService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AppSessionTest extends DatabaseTest {
    private static final String VERIFIER = "a-secret-that-stays-in-the-app";

    @Autowired AppSessionService sessions;

    private ResultActions exchange(String code, String verifier) throws Exception {
        return mvc.perform(post("/api/v1/app/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\",\"verifier\":\"" + verifier + "\",\"device\":\"Pixel\"}"));
    }

    private String signIn(String owner) throws Exception {
        String body = exchange(sessions.createCode(owner, Hashes.sha256(VERIFIER)), VERIFIER)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data.token");
    }

    private static MockHttpServletRequestBuilder with(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    @Test
    void appSeesOnlyTheAccountThatSignedIn() throws Exception {
        long own = transaction(ALICE, "640", "DEBIT", "GROCERIES", "2026-12-20 18:30");
        long other = transaction(BOB, "900", "DEBIT", "FUEL", "2026-12-20 18:30");
        String token = signIn(ALICE);
        assertThat(count("device_tokens WHERE token_hash = ?", token)).isZero();

        mvc.perform(with(get("/api/v1/auth/me"), token)).andExpect(jsonPath("$.data.email").value("alice@example.com"))
                .andExpect(jsonPath("$.data.name").value("Test"));
        assertThat(count("app_users")).isEqualTo(2);
        mvc.perform(with(get("/api/v1/dashboard/summary?month=2026-12"), token))
                .andExpect(jsonPath("$.data.totalExpenses").value(640));
        // Writing needs no CSRF token, but still checks the owner.
        mvc.perform(with(delete("/api/v1/transactions/" + other + "?version=0"), token)).andExpect(status().isNotFound());
        mvc.perform(with(delete("/api/v1/transactions/" + own + "?version=0"), token)).andExpect(status().isOk());
        mvc.perform(with(get("/api/v1/admin/users"), token)).andExpect(status().isForbidden());
    }

    @Test
    void codeWorksOnceAndOnlyWithTheSecret() throws Exception {
        String code = sessions.createCode(ALICE, Hashes.sha256(VERIFIER));
        exchange(code, "wrong").andExpect(status().isBadRequest());
        exchange(code, VERIFIER).andExpect(status().isBadRequest());

        code = sessions.createCode(ALICE, Hashes.sha256(VERIFIER));
        jdbc.update("UPDATE app_sign_ins SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second'");
        exchange(code, VERIFIER).andExpect(status().isBadRequest());
        assertThat(count("device_tokens")).isZero();
    }

    @Test
    void signingOutOrRemovingThePhoneEndsAccess() throws Exception {
        String token = signIn(ALICE);
        mvc.perform(with(delete("/api/v1/app/session"), token)).andExpect(status().isOk());
        mvc.perform(with(get("/api/v1/auth/me"), token)).andExpect(status().isUnauthorized());

        token = signIn(ALICE);
        Long id = jdbc.queryForObject("SELECT id FROM device_tokens WHERE revoked_at IS NULL", Long.class);
        mvc.perform(delete("/api/v1/devices/" + id).with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        mvc.perform(with(get("/api/v1/auth/me"), token)).andExpect(status().isUnauthorized());

        token = signIn(ALICE);
        jdbc.update("UPDATE device_tokens SET last_used_at = CURRENT_TIMESTAMP - INTERVAL '91 days'");
        mvc.perform(with(get("/api/v1/auth/me"), token)).andExpect(status().isUnauthorized());
    }

    @Test
    void smsTokensAndAppTokensAreNotInterchangeable() throws Exception {
        String app = signIn(ALICE);
        mvc.perform(with(post("/api/v1/ingest/sms"), app).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        // A browser session does not help a request that carries a bad app token.
        mvc.perform(with(get("/api/v1/auth/me"), "fpa_wrong").with(as(ALICE))).andExpect(status().isUnauthorized());
    }

    @Test
    void signInStartsAtGoogle() throws Exception {
        String challenge = Hashes.sha256(VERIFIER);
        mvc.perform(get("/api/v1/app/sign-in?state=0123456789abcdef&challenge=" + challenge))
                .andExpect(redirectedUrl("/oauth2/authorization/google?choose=true"));
        mvc.perform(get("/oauth2/authorization/google?choose=true"))
                .andExpect(header().string("Location", containsString("prompt=select_account")));
        mvc.perform(get("/api/v1/app/sign-in?state=x%26code=1&challenge=" + challenge)).andExpect(status().isBadRequest());
    }
}
