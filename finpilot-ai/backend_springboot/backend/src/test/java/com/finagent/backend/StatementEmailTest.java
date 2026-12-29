package com.finagent.backend;

import com.finagent.backend.client.GmailAttachmentClient;
import com.finagent.backend.client.GmailAttachmentClient.Mail;
import com.finagent.backend.client.GmailAttachmentClient.Pdf;
import com.finagent.backend.client.GoogleTokenClient;
import com.finagent.backend.client.StatementClient;
import com.finagent.backend.dto.response.GmailMessageListResponse;
import com.finagent.backend.dto.response.GmailSyncRunResponse;
import com.finagent.backend.security.TokenEncryptionService;
import com.finagent.backend.service.GmailIncrementalSyncService;
import com.finagent.backend.service.GmailService;
import com.finagent.backend.service.GmailSyncService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class StatementEmailTest extends DatabaseTest {
    private static final String SBI = "\"State Bank of India\" <estatement@alerts.sbi.bank.in>";
    private static final String TEXT = "Never share your password. The password is the last 5 digits of your mobile and birth date DDMMYY.";

    private static final LocalDate TODAY = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
    private static final LocalDate LAST_MONTH = TODAY.withDayOfMonth(1).minusDays(5);

    private static StatementClient.Row row(String key, String amount, LocalDate day) {
        return new StatementClient.Row(key, amount, "TEA STALL", day + "T00:00:00+05:30", "DEBIT", "UPI", null, null, "UNCATEGORIZED");
    }

    @MockitoBean StatementClient client;
    @MockitoBean GmailService gmail;
    @MockitoBean GmailAttachmentClient attachments;
    @MockitoBean GoogleTokenClient google;
    @MockitoBean GmailIncrementalSyncService alerts;
    @Autowired GmailSyncService sync;
    @Autowired TokenEncryptionService encryption;

    @BeforeEach
    void connect() {
        jdbc.update("""
                INSERT INTO gmail_connections (user_id, refresh_token_ciphertext) VALUES (?, ?)
                """, id(ALICE), encryption.encrypt("refresh", id(ALICE)));
        when(google.refreshAccessToken("refresh")).thenReturn(new GoogleTokenClient.RefreshResult("token", null));
        when(alerts.synchronize(any(), any(), any(), any())).thenReturn(new GmailSyncRunResponse("SUCCESS", 1, 1, 0, 0, 0, 0));
        when(attachments.download(any(), any(), any())).thenReturn(new byte[]{1});
    }

    private Long id(String owner) {
        return jdbc.queryForObject("SELECT id FROM app_users WHERE owner_key = ?", Long.class, owner);
    }

    private void inbox(String... ids) {
        when(gmail.getMessages(any(), anyInt(), any(), any())).thenReturn(new GmailMessageListResponse(
                Stream.of(ids).map(i -> new GmailMessageListResponse.GmailMessage(i, i)).toList(), null, null));
    }

    private void mail(String id, String sender, String subject, boolean authenticated, String... parts) {
        when(attachments.read(any(), eq(id))).thenReturn(new Mail(sender, subject, Instant.now(),
                authenticated, TEXT, Stream.of(parts).map(p -> new Pdf(p, 10, "a", null)).toList()));
    }

    /** A statement with one payment that only opens with this password. */
    private void lock(String password) {
        when(client.read(any(), any())).thenAnswer(call -> {
            int index = call.<List<String>>getArgument(1).indexOf(password);
            if (index < 0) return new StatementClient.Statement("PASSWORD_WRONG", null, false, null, null, null, null, null, null, null);
            return new StatementClient.Statement("READ", "ACCOUNT", true, index, "SBI", "1234", LAST_MONTH, TODAY,
                    List.of(row("old", "45.00", LAST_MONTH), row("k", "60.00", TODAY)),
                    List.of());
        });
    }

    private ResultActions profile(String body) throws Exception {
        return mvc.perform(put("/api/v1/profile").with(as(ALICE)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions alertList(String owner) throws Exception {
        return mvc.perform(get("/api/v1/statements/emails").with(as(owner)));
    }

    private ResultActions retry(String owner, long id, String body) throws Exception {
        return mvc.perform(post("/api/v1/statements/emails/" + id + "/retry").with(as(owner)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private long alertId() {
        return jdbc.queryForObject("SELECT id FROM statement_emails WHERE status LIKE 'PASSWORD%'", Long.class);
    }

    @Test
    void lockedStatementOpensOnceTheProfileIsFilledIn() throws Exception {
        inbox("m1");
        mail("m1", SBI, "Your e-Statement", true, "1");
        lock("43210050190");

        assertThat(sync.syncUser(id(ALICE)).statementsRead()).isZero();
        alertList(ALICE).andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].status").value("PASSWORD_REQUIRED"))
                .andExpect(jsonPath("$.data[0].sender").value("State Bank of India"))
                .andExpect(jsonPath("$.data[0].passwordHint").value(org.hamcrest.Matchers.containsString("last 5 digits")));
        alertList(BOB).andExpect(jsonPath("$.data", hasSize(0)));

        // Nothing changed, so the file is not fetched again.
        sync.syncUser(id(ALICE));
        verify(attachments, times(1)).read(any(), any());

        profile("{\"phone\":\"+91 98765 43210\",\"birthDate\":\"1990-01-05\",\"pan\":\"abcde1234f\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phone").value("••••••3210")).andExpect(jsonPath("$.data.birthDate").value("••/••/1990"))
                .andExpect(jsonPath("$.data.pan").value("••••••234F"));
        var run = sync.syncUser(id(ALICE));
        assertThat(run.status()).isEqualTo("SUCCESS");
        assertThat(run.importedForReview()).isEqualTo(1);
        assertThat(run.statementsRead()).isEqualTo(1);
        assertThat(run.statementPayments()).isEqualTo(1);
        assertThat(run.earlierPayments()).isEqualTo(1);
        alertList(ALICE).andExpect(jsonPath("$.data", hasSize(0)));
        assertThat(count("pending_transactions WHERE source = 'PDF'")).isEqualTo(1);
    }

    @Test
    void typedPasswordIsKeptEncryptedAndOpensTheNextStatement() throws Exception {
        inbox("m1");
        mail("m1", SBI, "Account statement", true, "1");
        lock("CUST77");
        sync.syncUser(id(ALICE));

        retry(BOB, alertId(), "{}").andExpect(status().isConflict());
        retry(ALICE, alertId(), "{\"password\":\"nope\",\"remember\":true}").andExpect(jsonPath("$.data.status").value("PASSWORD_WRONG"));
        assertThat(count("statement_passwords")).isZero();
        retry(ALICE, alertId(), "{\"password\":\"CUST77\",\"remember\":true}").andExpect(jsonPath("$.data.status").value("READ"));
        assertThat(jdbc.queryForObject("SELECT password_ciphertext FROM statement_passwords", String.class)).startsWith("v1.").doesNotContain("CUST77");

        inbox("m1", "m2");
        mail("m2", SBI, "Account statement", true, "1");
        assertThat(sync.syncUser(id(ALICE)).statementsRead()).isEqualTo(1);
        // Opened by hand, so the whole statement was read.
        assertThat(count("pending_transactions WHERE source = 'PDF'")).isEqualTo(2);

        long saved = jdbc.queryForObject("SELECT id FROM statement_passwords", Long.class);
        mvc.perform(delete("/api/v1/profile/passwords/" + saved).with(as(BOB)).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/profile/passwords/" + saved).with(as(ALICE)).with(csrf()))
                .andExpect(jsonPath("$.data.savedPasswords", hasSize(0)));
    }

    @Test
    void anotherUserCannotTouchAnAlert() throws Exception {
        jdbc.update("INSERT INTO gmail_connections (user_id, refresh_token_ciphertext) VALUES (?, ?)", id(BOB), encryption.encrypt("refresh", id(BOB)));
        inbox("m1");
        mail("m1", SBI, "Account statement", true, "1");
        lock("x");
        sync.syncUser(id(ALICE));
        retry(BOB, alertId(), "{\"password\":\"x\"}").andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/statements/emails/" + alertId() + "/dismiss").with(as(BOB)).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/statements/emails/" + alertId() + "/dismiss").with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        alertList(ALICE).andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void onlyBankStatementsAreOpenedAndFailuresAreTriedAgain() throws Exception {
        inbox("shop", "card", "broken");
        mail("shop", "Shop <a@shop.com>", "Your statement", true, "1");
        mail("card", SBI, "Credit Card statement", true, "1");
        when(attachments.read(any(), eq("broken"))).thenThrow(new RestClientException("down"));
        lock("x");
        assertThat(sync.syncUser(id(ALICE)).status()).isEqualTo("SUCCESS");
        verify(attachments, times(1)).download(any(), eq("card"), any());
        verify(attachments, times(1)).download(any(), any(), any());
        alertList(ALICE).andExpect(jsonPath("$.data", hasSize(1))).andExpect(jsonPath("$.data[0].status").value("PASSWORD_REQUIRED"));
        assertThat(count("statement_emails WHERE message_id = 'broken'")).isZero();
        sync.syncUser(id(ALICE));
        verify(attachments, times(2)).read(any(), eq("broken"));
        verify(attachments, times(1)).read(any(), eq("shop"));
    }

    @Test
    void cardDigitsFromAlertsHelpOpenItsStatement() throws Exception {
        load(ALICE, Alert.of(com.finagent.backend.entity.enums.SourceType.GMAIL, "g", "9.00", "Tea", "2026-10-01T12:00:00+05:30").last4("4321"));
        profile("{\"name\":\"Asha Kumar\"}").andExpect(status().isOk());
        lock("ASHA4321");
        inbox("card");
        mail("card", "HDFC Bank <x@hdfcbank.net>", "Credit Card Statement", true, "1");
        assertThat(sync.syncUser(id(ALICE)).statementsRead()).isEqualTo(1);
    }

    @Test
    void anEarlierMonthIsAddedOnlyOnRequest() throws Exception {
        profile("{\"name\":\"ANYT\",\"birthDate\":\"1990-01-05\"}").andExpect(status().isOk());
        lock("ANYT0501");
        inbox("m1");
        mail("m1", SBI, "Account statement", true, "1");
        sync.syncUser(id(ALICE));
        assertThat(count("pending_transactions WHERE amount = 45")).isZero();

        String month = java.time.YearMonth.from(LAST_MONTH).toString();
        for (int added : new int[]{1, 0}) {
            mvc.perform(post("/api/v1/past-months/" + month + "/statements").with(as(ALICE)).with(csrf()))
                    .andExpect(jsonPath("$.data.payments").value(added));
        }
        assertThat(count("pending_transactions WHERE source = 'PDF'")).isEqualTo(2);

        inbox();
        mvc.perform(post("/api/v1/past-months/" + month + "/alerts").with(as(ALICE)).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.scanned").value(0));
        verify(gmail).getMessages(any(), eq(20), contains(" before:"), isNull());
        for (String bad : new String[]{java.time.YearMonth.from(TODAY).toString(), "x"}) {
            mvc.perform(post("/api/v1/past-months/" + bad + "/alerts").with(as(ALICE)).with(csrf())).andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/v1/past-months/" + month + "/alerts").with(as(BOB)).with(csrf())).andExpect(status().isConflict());
    }

    @Test
    void unconfirmedSenderNeverPostsAutomatically() throws Exception {
        long first = load(ALICE, Alert.of(com.finagent.backend.entity.enums.SourceType.SMS, "s1", "10.00", "Tea Stall", "2026-10-01T12:00:00+05:30")).pendingId();
        jdbc.update("UPDATE pending_transactions SET category = 'FOOD_AND_DINING' WHERE id = ?", first);
        mvc.perform(post("/api/v1/pending-transactions/" + first + "/approve?version=" + version("pending_transactions", first))
                .with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        profile("{\"name\":\"ANYT\",\"birthDate\":\"1990-01-05\"}").andExpect(status().isOk());
        lock("ANYT0501");
        inbox("fake");
        mail("fake", SBI, "Account statement", false, "1");
        sync.syncUser(id(ALICE));
        assertThat(count("transactions")).isEqualTo(1);
        assertThat(count("pending_transactions WHERE source = 'PDF' AND status = 'REVIEW_REQUIRED'")).isEqualTo(1);

        // The same statement from a confirmed bank sender does use the known store.
        jdbc.update("DELETE FROM transaction_sources WHERE source_event_id LIKE 'stmt-%'");
        jdbc.update("DELETE FROM pending_transactions WHERE source = 'PDF'");
        inbox("real");
        mail("real", SBI, "Account statement", true, "1");
        sync.syncUser(id(ALICE));
        assertThat(count("transactions")).isEqualTo(2);
    }

    @Test
    void profileIsValidatedEncryptedAndCanBeRemoved() throws Exception {
        for (String bad : List.of("{\"phone\":\"12345\"}", "{\"pan\":\"ABC\"}", "{\"birthDate\":\"2999-01-01\"}", "{\"birthDate\":\"x\"}", "{\"name\":\"<b>\"}")) {
            profile(bad).andExpect(status().isBadRequest());
        }
        mvc.perform(put("/api/v1/profile").with(as(ALICE)).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        profile("{\"name\":\"Asha Kumar\",\"pan\":\"ABCDE1234F\"}").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT pan_ciphertext || name_ciphertext FROM user_profiles", String.class))
                .doesNotContain("ABCDE1234F").doesNotContain("Asha");
        profile("{\"pan\":\"\"}").andExpect(jsonPath("$.data.name").value("Asha Kumar")).andExpect(jsonPath("$.data.pan").isEmpty());
        mvc.perform(get("/api/v1/profile").with(as(BOB))).andExpect(jsonPath("$.data.name").isEmpty());
    }
}
