package com.finagent.backend;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SmsTest extends DatabaseTest {
    private static final String TEXT = "{\"body\":\"Rs.250 debited to RAVI UPI Ref 634512345678\"}";

    @BeforeEach
    void extractor() {
        when(extraction.extractSmsCandidate(any(), any(), any(), any())).thenAnswer(call ->
                extracted(call.getArgument(0), "250.00", "Ravi", "2026-12-10T12:00:00+05:30", "634512345678"));
    }

    @Test
    void pastedMessageGoesToReviewOnce() throws Exception {
        var request = post("/api/v1/sms/import").with(as(ALICE)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(TEXT);
        mvc.perform(request).andExpect(jsonPath("$.data.status").value("IMPORTED"));
        mvc.perform(request).andExpect(jsonPath("$.data.status").value("ALREADY_IMPORTED"));
        assertThat(count("pending_transactions WHERE source='SMS' AND status='REVIEW_REQUIRED'")).isEqualTo(1);
        assertThat(count("transactions")).isZero();
    }

    @Test
    void problemsAreReportedClearly() throws Exception {
        var request = post("/api/v1/sms/import").with(as(ALICE)).with(csrf()).contentType(MediaType.APPLICATION_JSON);
        mvc.perform(request.content("{\"body\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(request.content("{\"body\":\"x\",\"receivedAt\":\"yesterday\"}")).andExpect(status().isBadRequest());
        when(extraction.extractSmsCandidate(any(), any(), any(), any()))
                .thenThrow(HttpClientErrorException.create(HttpStatus.UNPROCESSABLE_ENTITY, "", null, null, null));
        mvc.perform(request.content(TEXT)).andExpect(jsonPath("$.data.status").value("UNSUPPORTED"));
        org.mockito.Mockito.reset(extraction);
        when(extraction.extractSmsCandidate(any(), any(), any(), any())).thenThrow(new ResourceAccessException("down"));
        mvc.perform(request.content(TEXT)).andExpect(status().isServiceUnavailable());
        assertThat(count("pending_transactions")).isZero();
    }

    @Test
    void phoneTokenCanOnlySendMessagesForItsOwner() throws Exception {
        String created = mvc.perform(post("/api/v1/devices").with(as(ALICE)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"My phone\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(created, "$.data.token");
        int id = JsonPath.read(created, "$.data.id");
        assertThat(count("device_tokens WHERE token_hash = ?", token)).isZero();

        // No session and no CSRF token: the device token alone is enough here...
        mvc.perform(post("/api/v1/ingest/sms").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(TEXT)).andExpect(jsonPath("$.data").value("IMPORTED"));
        assertThat(count("pending_transactions WHERE owner_key = ?", ALICE)).isEqualTo(1);
        // ...and useless anywhere else.
        mvc.perform(get("/api/v1/dashboard/summary").header("Authorization", "Bearer " + token))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/api/v1/ingest/sms").with(as(ALICE)).contentType(MediaType.APPLICATION_JSON).content(TEXT))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/ingest/sms").contentType(MediaType.APPLICATION_JSON).content(TEXT))
                .andExpect(status().isUnauthorized());

        mvc.perform(delete("/api/v1/devices/" + id).with(as(BOB)).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/devices/" + id).with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/v1/ingest/sms").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(TEXT)).andExpect(status().isUnauthorized());
    }
}
