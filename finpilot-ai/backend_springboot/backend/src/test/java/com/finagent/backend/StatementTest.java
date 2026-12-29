package com.finagent.backend;

import com.finagent.backend.client.StatementClient;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.util.List;

import static com.finagent.backend.entity.enums.SourceType.GMAIL;
import static com.finagent.backend.entity.enums.SourceType.SMS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class StatementTest extends DatabaseTest {
    private static final String REF = "634512345678";

    @MockitoBean StatementClient client;

    private static StatementClient.Row row(String key, String amount, String merchant, String day, String ref) {
        return new StatementClient.Row(key, amount, merchant, day + "T00:00:00+05:30", "DEBIT", "UPI", null, ref, "UNCATEGORIZED");
    }

    private ResultActions upload(StatementClient.Row... rows) throws Exception {
        when(client.read(any(), any())).thenReturn(new StatementClient.Statement("READ", "ACCOUNT", true, null, "SBI", "1234",
                LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-31"), List.of(rows), List.of()));
        return mvc.perform(multipart("/api/v1/statements").file(new MockMultipartFile("file", "s.pdf", "application/pdf", new byte[]{1}))
                .with(as(ALICE)).with(csrf())).andExpect(status().isOk());
    }

    private void approve(long id) throws Exception {
        mvc.perform(post("/api/v1/pending-transactions/" + id + "/approve?version=" + version("pending_transactions", id))
                .with(as(ALICE)).with(csrf())).andExpect(status().isOk());
    }

    private void setCategory(long id, String category) {
        jdbc.update("UPDATE pending_transactions SET category = ? WHERE id = ?", category, id);
    }

    @Test
    void statementAddsOnlyWhatAlertsMissed() throws Exception {
        load(ALICE, Alert.of(GMAIL, "m1", "60.00", "Shitala", "2026-12-10T12:00:00+05:30").ref(REF));
        load(ALICE, Alert.of(SMS, "s1", "80.00", "Tea", "2026-12-11T09:00:00+05:30").last4("234"));
        load(ALICE, Alert.of(GMAIL, "m2", "90.00", "Cafe", "2026-12-12T09:00:00+05:30"));
        load(ALICE, Alert.of(GMAIL, "m3", "70.00", "Card shop", "2026-12-13T09:00:00+05:30").last4("9999"));
        StatementClient.Row[] rows = {
                row("a", "60.00", "SHITALA", "2026-12-10", REF),       // same reference
                row("b", "80.00", "TEA", "2026-12-11", null),          // same account and day
                row("c", "80.00", "TEA", "2026-12-11", null),          // a second cup, never alerted
                row("d", "90.00", "CAFE", "2026-12-12", null),         // account unknown: ask
                row("e", "70.00", "STORE", "2026-12-13", null)};       // another account's payment
        upload(rows).andExpect(jsonPath("$.data.alreadyRecorded").value(2))
                .andExpect(jsonPath("$.data.added").value(2)).andExpect(jsonPath("$.data.possibleDuplicates").value(1));
        assertThat(count("pending_transactions")).isEqualTo(7);
        upload(rows).andExpect(jsonPath("$.data.alreadyRecorded").value(5)).andExpect(jsonPath("$.data.added").value(0));
        assertThat(count("pending_transactions")).isEqualTo(7);
        mvc.perform(get("/api/v1/statements").with(as(ALICE))).andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].added").value(2));
        mvc.perform(get("/api/v1/statements").with(as(BOB))).andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void cardStatementMatchesAlertsAndAddsTheRest() throws Exception {
        load(ALICE, Alert.of(GMAIL, "m1", "60.00", "Tea", "2026-12-10T12:00:00+05:30").last4("1234"));
        load(ALICE, Alert.of(GMAIL, "m2", "80.00", "Cafe", "2026-12-11T23:58:00+05:30").last4("1234"));
        load(ALICE, Alert.of(GMAIL, "m3", "60.00", "Tea", "2026-12-14T12:00:00+05:30").last4("5678"));
        long known = load(ALICE, Alert.of(SMS, "s1", "10.00", "Book Shop", "2026-11-01T12:00:00+05:30")).pendingId();
        setCategory(known, "SHOPPING");
        approve(known);
        var rows = List.of(card("a", "60.00", "TEA", "2026-12-10", "DEBIT", "1234"), card("b", "80.00", "CAFE", "2026-12-12", "DEBIT", "1234"),
                card("c", "60.00", "TEA", "2026-12-14", "DEBIT", "1234"), card("d", "500.00", "PAYMENT RECEIVED", "2026-12-15", "CREDIT", "1234"),
                card("e", "20.00", "BOOK SHOP", "2026-12-16", "DEBIT", "1234"));
        // Totals not confirmed: nothing is approved on its own.
        when(client.read(any(), any())).thenReturn(new StatementClient.Statement("READ", "CARD", false, null, "ICICI Bank", "1234",
                LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-16"), rows, List.of()));
        mvc.perform(multipart("/api/v1/statements").file(new MockMultipartFile("file", new byte[]{1})).with(as(ALICE)).with(csrf()))
                .andExpect(jsonPath("$.data.card").value(true)).andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.alreadyRecorded").value(1)).andExpect(jsonPath("$.data.possibleDuplicates").value(1))
                .andExpect(jsonPath("$.data.autoApproved").value(0)).andExpect(jsonPath("$.data.added").value(3));
        assertThat(jdbc.queryForObject("SELECT account_last4 FROM pending_transactions WHERE amount = 500", String.class)).isEqualTo("1234");
        mvc.perform(get("/api/v1/statements").with(as(ALICE))).andExpect(jsonPath("$.data[0].card").value(true));
    }

    private static StatementClient.Row card(String key, String amount, String merchant, String day, String type, String last4) {
        return new StatementClient.Row(key, amount, merchant, day + "T00:00:00+05:30", type, "CREDIT_CARD", null, null,
                "CREDIT".equals(type) ? "CARD_BILL_PAYMENT" : "UNCATEGORIZED", last4);
    }

    @Test
    void lateAlertLinksToTheStatementRow() throws Exception {
        upload(row("a", "60.00", "SHITALA", "2026-12-10", null));
        var late = Alert.of(SMS, "s1", "60.00", "Shitala", "2026-12-10T18:00:00+05:30").last4("1234");
        assertThat(load(ALICE, late).linked()).isTrue();
        // One row covers one SMS; a second SMS is a payment the statement does not show.
        assertThat(load(ALICE, Alert.of(SMS, "s2", "60.00", "Other", "2026-12-10T20:00:00+05:30").last4("1234")).linked()).isFalse();
    }

    @Test
    void lockedStatementImportsNothing() throws Exception {
        when(client.read(any(), any())).thenReturn(new StatementClient.Statement("PASSWORD_WRONG", null, false, null, null, null, null, null, null, null));
        mvc.perform(multipart("/api/v1/statements").file(new MockMultipartFile("file", new byte[]{1}))
                        .file(new MockMultipartFile("password", "wrong".getBytes())).with(as(ALICE)).with(csrf()))
                .andExpect(jsonPath("$.data.status").value("PASSWORD_WRONG"));
        mvc.perform(multipart("/api/v1/statements").with(as(ALICE)).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/statements").file(new MockMultipartFile("file", new byte[]{1})).with(as(ALICE)))
                .andExpect(status().isForbidden());
        assertThat(count("statement_imports")).isZero();
    }

    @Test
    void knownStoreIsApprovedWithinTheLimitOnly() throws Exception {
        String day = "T12:00:00+05:30";
        long first = load(ALICE, Alert.of(SMS, "s1", "60.00", "Tea Stall", "2026-12-01" + day)).pendingId();
        assertThat(count("transactions")).isZero();
        setCategory(first, "FOOD_AND_DINING");
        approve(first);

        assertThat(load(ALICE, Alert.of(SMS, "s2", "75.00", "TEA STALL", "2026-12-02" + day)).autoApproved()).isTrue();
        assertThat(jdbc.queryForObject("SELECT category FROM transactions WHERE amount = 75", String.class)).isEqualTo("FOOD_AND_DINING");
        // Over the limit, a repeat of the same payment, an unreviewed UPI ID, money received, another user.
        assertThat(load(ALICE, Alert.of(SMS, "s3", "2000.01", "Tea Stall", "2026-12-03" + day)).autoApproved()).isFalse();
        assertThat(load(ALICE, Alert.of(SMS, "s4", "75.00", "Tea Stall", "2026-12-02T12:02:00+05:30")).autoApproved()).isFalse();
        assertThat(load(ALICE, Alert.of(SMS, "s5", "20.00", "Tea Stall", "2026-12-04" + day).upi("else@upi")).autoApproved()).isFalse();
        assertThat(load(ALICE, Alert.of(SMS, "s6", "30.00", "Tea Stall", "2026-12-04" + day).credit()).autoApproved()).isFalse();
        assertThat(load(BOB, Alert.of(SMS, "s7", "40.00", "Tea Stall", "2026-12-04" + day)).autoApproved()).isFalse();
        // An email is trusted only when the caller confirmed a bank sender.
        assertThat(load(ALICE, Alert.of(GMAIL, "m1", "41.00", "Tea Stall", "2026-12-05" + day)).autoApproved()).isFalse();

        upload(row("x", "42.00", "TEA STALL", "2026-12-06", null)).andExpect(jsonPath("$.data.autoApproved").value(1));

        mvc.perform(post("/api/v1/auto-approval/known-merchants?enabled=false").with(as(ALICE)).with(csrf()))
                .andExpect(jsonPath("$.data.trustKnownMerchants").value(false));
        assertThat(load(ALICE, Alert.of(SMS, "s8", "43.00", "Tea Stall", "2026-12-07" + day)).autoApproved()).isFalse();
    }
}
