package com.finagent.backend;

import com.finagent.backend.service.GmailFailureTracker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import static com.finagent.backend.entity.enums.SourceType.GMAIL;
import static com.finagent.backend.entity.enums.SourceType.SMS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LedgerTest extends DatabaseTest {
    private static final String NOON = "2026-12-10T12:00:00+05:30";
    private static final String REF = "634512345678";

    @Autowired GmailFailureTracker failures;

    private void post(String path, int status) throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .with(as(ALICE)).with(csrf())).andExpect(status().is(status));
    }

    // --- Several alerts, one payment

    @Test
    void sameReferenceIsOnePaymentAndFillsMissingDetails() {
        var mail = load(ALICE, Alert.of(GMAIL, "m1", "250.00", "Ravi", NOON).ref(REF));
        var sms = load(ALICE, Alert.of(SMS, "s1", "250.00", "ravi@upi", "2026-12-10T12:01:00+05:30")
                .ref(REF).upi("ravi@upi").last4("1234"));

        assertThat(sms.linked()).isTrue();
        assertThat(sms.pendingId()).isEqualTo(mail.pendingId());
        assertThat(count("pending_transactions")).isEqualTo(1);
        assertThat(count("transaction_sources")).isEqualTo(2);
        assertThat(jdbc.queryForMap("SELECT upi_id, account_last4, merchant FROM pending_transactions"))
                .containsEntry("upi_id", "ravi@upi").containsEntry("account_last4", "1234").containsEntry("merchant", "Ravi");
        // Reading the same SMS again changes nothing.
        assertThat(load(ALICE, Alert.of(SMS, "s1", "250.00", "ravi@upi", NOON).ref(REF))).isNull();
    }

    @Test
    void differentReferencesOrAccountsStaySeparate() {
        load(ALICE, Alert.of(GMAIL, "m1", "250.00", "Ravi", NOON).ref(REF));
        var other = load(ALICE, Alert.of(SMS, "s1", "250.00", "Ravi", NOON).ref("634599999999"));
        assertThat(other.linked() || other.possibleDuplicate()).isFalse();

        load(ALICE, Alert.of(GMAIL, "m2", "80.00", "Tea", NOON).last4("1111"));
        assertThat(load(ALICE, Alert.of(SMS, "s2", "80.00", "Tea", NOON).last4("2222")).possibleDuplicate()).isFalse();
    }

    @Test
    void anotherUsersPaymentIsNeverMatched() {
        load(BOB, Alert.of(GMAIL, "m1", "250.00", "Ravi", NOON).ref(REF));
        var mine = load(ALICE, Alert.of(SMS, "s1", "250.00", "Ravi", NOON).ref(REF));
        assertThat(mine.linked() || mine.possibleDuplicate()).isFalse();
    }

    @Test
    void possibleDuplicateMustBeResolvedBeforeApproval() throws Exception {
        long first = load(ALICE, Alert.of(GMAIL, "m1", "250.00", "Ravi", NOON)).pendingId();
        var second = load(ALICE, Alert.of(SMS, "s1", "250.00", "Ravi K", "2026-12-10T12:02:00+05:30"));
        assertThat(second.possibleDuplicate()).isTrue();
        long id = second.pendingId();

        mvc.perform(get("/api/v1/reconciliation/pending").with(as(ALICE)))
                .andExpect(jsonPath("$.data[?(@.pendingId == " + id + ")].duplicate.merchant").value("Ravi"));
        post("/api/v1/pending-transactions/" + id + "/approve?version=" + version("pending_transactions", id), 409);
        assertThat(count("transactions")).isZero();

        // Somebody else cannot resolve it.
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/v1/reconciliation/pending/" + id + "/merge?version=0")
                .with(as(BOB)).with(csrf())).andExpect(status().isNotFound());

        post("/api/v1/reconciliation/pending/" + id + "/merge?version=" + version("pending_transactions", id), 200);
        assertThat(count("pending_transactions WHERE status = 'REVIEW_REQUIRED'")).isEqualTo(1);
        assertThat(count("transaction_sources WHERE pending_id = ?", first)).isEqualTo(2);

        post("/api/v1/pending-transactions/" + first + "/approve?version=" + version("pending_transactions", first), 200);
        assertThat(count("transactions")).isEqualTo(1);
        mvc.perform(get("/api/v1/dashboard/recent-transactions?month=2026-12&limit=10").with(as(ALICE)))
                .andExpect(jsonPath("$.data[0].sources").value("GMAIL,SMS"));
    }

    @Test
    void differentPaymentsCanBothBeApproved() throws Exception {
        long first = load(ALICE, Alert.of(GMAIL, "m1", "250.00", "Ravi", NOON)).pendingId();
        long id = load(ALICE, Alert.of(SMS, "s1", "250.00", "Ravi", NOON)).pendingId();
        post("/api/v1/reconciliation/pending/" + id + "/keep-separate?version=" + version("pending_transactions", id), 200);
        for (long row : new long[]{first, id}) {
            post("/api/v1/pending-transactions/" + row + "/approve?version=" + version("pending_transactions", row), 200);
        }
        assertThat(count("transactions")).isEqualTo(2);
    }

    @Test
    void lateAlertLinksToAnApprovedPayment() throws Exception {
        long id = load(ALICE, Alert.of(GMAIL, "m1", "250.00", "Ravi", NOON).ref(REF)).pendingId();
        post("/api/v1/pending-transactions/" + id + "/approve?version=" + version("pending_transactions", id), 200);
        assertThat(load(ALICE, Alert.of(SMS, "s1", "250.00", "Ravi", NOON).ref(REF).upi("r@upi")).linked()).isTrue();
        assertThat(jdbc.queryForObject("SELECT upi_id FROM transactions", String.class)).isEqualTo("r@upi");
        assertThat(count("transactions")).isEqualTo(1);
    }

    // --- Correcting confirmed transactions

    private String body(long version, String category, String amount) {
        return """
                {"version":%d,"amount":%s,"merchant":"Big Shop","category":"%s",
                 "transactionDate":"2026-12-05T10:00:00+05:30","transactionType":"DEBIT","paymentMethod":"UPI"}
                """.formatted(version, amount, category);
    }

    @Test
    void editChecksOwnerVersionAndValues() throws Exception {
        long id = transaction(ALICE, "100", "DEBIT", "OTHER", "2026-12-05 10:00");
        String url = "/api/v1/transactions/" + id;
        var json = MediaType.APPLICATION_JSON;
        mvc.perform(put(url).with(as(BOB)).with(csrf()).contentType(json).content(body(0, "GROCERIES", "90")))
                .andExpect(status().isNotFound());
        mvc.perform(put(url).with(as(ALICE)).contentType(json).content(body(0, "GROCERIES", "90")))
                .andExpect(status().isForbidden());
        mvc.perform(put(url).with(as(ALICE)).with(csrf()).contentType(json).content(body(0, "GROCERIES", "-1")))
                .andExpect(status().isBadRequest());
        mvc.perform(put(url).with(as(ALICE)).with(csrf()).contentType(json).content("{bad"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(url).with(as(ALICE)).with(csrf()).contentType(json).content(body(0, "GROCERIES", "90.50")))
                .andExpect(status().isOk());
        mvc.perform(put(url).with(as(ALICE)).with(csrf()).contentType(json).content(body(0, "TRAVEL", "10")))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForMap("SELECT category, merchant, amount::text AS amount FROM transactions"))
                .containsEntry("category", "GROCERIES").containsEntry("merchant", "Big Shop").containsEntry("amount", "90.50");
    }

    @Test
    void deletedTransactionIsNotImportedAgain() throws Exception {
        var alert = Alert.of(GMAIL, "m1", "250.00", "Ravi", NOON).ref(REF);
        long pending = load(ALICE, alert).pendingId();
        post("/api/v1/pending-transactions/" + pending + "/approve?version=" + version("pending_transactions", pending), 200);
        long id = jdbc.queryForObject("SELECT id FROM transactions", Long.class);
        String url = "/api/v1/transactions/" + id + "?version=" + version("transactions", id);
        mvc.perform(delete(url).with(as(BOB)).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete(url).with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        assertThat(count("transactions")).isZero();
        assertThat(load(ALICE, alert)).isNull();
        // The SMS for the same deleted payment does not bring it back either.
        assertThat(load(ALICE, Alert.of(SMS, "s1", "250.00", "Ravi", NOON).ref(REF)).linked()).isTrue();
        assertThat(count("pending_transactions WHERE status = 'REVIEW_REQUIRED'")).isZero();
    }

    // --- Totals

    @Test
    void cardBillsAreNotSpendingAndRefundsReduceIt() throws Exception {
        String day = "2026-12-05 10:00";
        transaction(ALICE, "50000", "CREDIT", "INCOME", day);
        transaction(ALICE, "2000", "DEBIT", "SHOPPING", day);
        transaction(ALICE, "500", "CREDIT", "SHOPPING", day);
        transaction(ALICE, "300", "DEBIT", "GROCERIES", day);
        transaction(ALICE, "1000", "DEBIT", "TRANSFER", day);
        transaction(ALICE, "2300", "DEBIT", "CARD_BILL_PAYMENT", day);
        transaction(ALICE, "2300", "CREDIT", "CARD_BILL_PAYMENT", day);
        transaction(BOB, "9999", "DEBIT", "SHOPPING", day);

        mvc.perform(get("/api/v1/dashboard/summary?month=2026-12").with(as(ALICE)))
                .andExpect(jsonPath("$.data.recordedCredits").value(50000.0))
                .andExpect(jsonPath("$.data.recordedDebits").value(2800.0))
                .andExpect(jsonPath("$.data.totalExpenses").value(1800.0))
                .andExpect(jsonPath("$.data.netCashFlow").value(47200.0))
                .andExpect(jsonPath("$.data.refunds").value(500.0))
                .andExpect(jsonPath("$.data.cardBillPayments").value(2300.0));
        mvc.perform(get("/api/v1/dashboard/categories?month=2026-12").with(as(ALICE)))
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[0].category").value("SHOPPING"))
                .andExpect(jsonPath("$.data[0].amount").value(1500.0));
        mvc.perform(get("/api/v1/dashboard/monthly-trend?month=2026-12&months=1").with(as(ALICE)))
                .andExpect(jsonPath("$.data[0].totalExpenses").value(1800.0))
                .andExpect(jsonPath("$.data[0].recordedCredits").value(50000.0));
    }

    @Test
    void allTimeCoversEveryMonthOfThisAccountOnly() throws Exception {
        mvc.perform(get("/api/v1/dashboard/all-time").with(as(ALICE)))
                .andExpect(jsonPath("$.data.transactionCount").value(0)).andExpect(jsonPath("$.data.trend", hasSize(0)));
        transaction(ALICE, "100", "DEBIT", "GROCERIES", "2024-01-05 10:00");
        transaction(ALICE, "900", "CREDIT", "INCOME", "2024-01-06 10:00");
        transaction(ALICE, "300", "DEBIT", "SHOPPING", "2026-12-05 10:00");
        transaction(ALICE, "50", "CREDIT", "SHOPPING", "2026-12-06 10:00");
        transaction(ALICE, "5000", "DEBIT", "INVESTMENT_PURCHASE", "2026-12-07 10:00");
        transaction(BOB, "9999", "DEBIT", "SHOPPING", "2020-01-05 10:00");
        mvc.perform(get("/api/v1/dashboard/all-time").with(as(ALICE)))
                .andExpect(jsonPath("$.data.firstMonth").value("2024-01"))
                .andExpect(jsonPath("$.data.lastMonth").value("2026-12"))
                .andExpect(jsonPath("$.data.trend", hasSize(36)))
                .andExpect(jsonPath("$.data.trend[35].investments").value(5000.0))
                .andExpect(jsonPath("$.data.recordedCredits").value(900.0))
                .andExpect(jsonPath("$.data.totalExpenses").value(350.0))
                .andExpect(jsonPath("$.data.investments").value(5000.0))
                .andExpect(jsonPath("$.data.categories[0].amount").value(250.0))
                .andExpect(jsonPath("$.data.merchants[0].amount").value(350.0));
    }

    @Test
    void emailedInvestmentIsShownUntilItsBankDebitIsMatched() throws Exception {
        long notice = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) + 1 FROM investment_notices", Long.class);
        jdbc.update("""
                INSERT INTO investment_notices (id, owner_key, source_message_id, institution, notice_type, received_at)
                VALUES (?, ?, 'n1', 'Fund', 'SIP', '2026-12-10T10:00:00+05:30')
                """, notice, ALICE);
        jdbc.update("""
                INSERT INTO investment_notice_details (notice_id, owner_key, extraction_status, extraction_source, pdf_status, amount, transaction_date)
                VALUES (?, ?, 'EXTRACTED', 'EMAIL_BODY', 'NO_PDF', 2500, '2026-12-09')
                """, notice, ALICE);
        var summary = get("/api/v1/dashboard/summary?month=2026-12").with(as(ALICE));
        mvc.perform(summary).andExpect(jsonPath("$.data.investmentsAwaitingDebit").value(2500.0));
        long debit = transaction(ALICE, "2500", "DEBIT", "INVESTMENT_PURCHASE", "2026-12-09 10:00");
        jdbc.update("UPDATE investment_notice_details SET matched_transaction_id = ? WHERE notice_id = ?", debit, notice);
        mvc.perform(summary).andExpect(jsonPath("$.data.investmentsAwaitingDebit").value(0))
                .andExpect(jsonPath("$.data.investmentsOut").value(2500.0));
    }

    // --- Learning by UPI ID

    @Test
    void categoryIsRememberedPerUpiId() throws Exception {
        long id = load(ALICE, Alert.of(GMAIL, "m1", "250.00", "Ravi", NOON).ref(REF).upi("ravi@upi")).pendingId();
        String edit = """
                {"version":%d,"amount":250.00,"merchant":"Ravi","category":"GROCERIES",
                 "transactionDate":"%s","transactionType":"DEBIT","paymentMethod":"UPI"}
                """.formatted(version("pending_transactions", id), NOON);
        mvc.perform(put("/api/v1/pending-transactions/" + id).with(as(ALICE)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(edit)).andExpect(status().isOk());
        long same = load(ALICE, Alert.of(GMAIL, "m2", "99.00", "RAVI KUMAR", NOON).upi("ravi@upi")).pendingId();
        long other = load(ALICE, Alert.of(GMAIL, "m3", "98.00", "Ravi", NOON).upi("ravi2@upi")).pendingId();
        assertThat(jdbc.queryForObject("SELECT category FROM pending_transactions WHERE id=?", String.class, same))
                .isEqualTo("GROCERIES");
        assertThat(jdbc.queryForObject("SELECT category FROM pending_transactions WHERE id=?", String.class, other))
                .isEqualTo("UNCATEGORIZED");
    }

    @Test
    void transferIsRememberedForThePerson() throws Exception {
        long first = load(ALICE, Alert.of(SMS, "s1", "10000.00", "KUNAL P", "2026-11-28T00:00:00+05:30").ref("633252654685")).pendingId();
        long waiting = load(ALICE, Alert.of(SMS, "s2", "500.00", "KUNAL P", "2026-11-27T00:00:00+05:30").ref("633144647049")).pendingId();
        jdbc.update("UPDATE pending_transactions SET category = 'TRANSFER' WHERE id = ?", first);
        post("/api/v1/pending-transactions/" + first + "/approve?version=" + version("pending_transactions", first), 200);

        String category = "SELECT category FROM pending_transactions WHERE id = ?";
        assertThat(jdbc.queryForObject(category, String.class, waiting)).isEqualTo("TRANSFER");
        var next = load(ALICE, Alert.of(SMS, "s3", "300.00", "Kunal P", "2026-12-02T00:00:00+05:30"));
        assertThat(jdbc.queryForObject(category, String.class, next.pendingId())).isEqualTo("TRANSFER");
        // A transfer gets its category but is still confirmed by the user.
        assertThat(next.autoApproved()).isFalse();
        var received = load(ALICE, Alert.of(SMS, "s4", "300.00", "KUNAL P", "2026-12-03T00:00:00+05:30").credit());
        assertThat(jdbc.queryForObject(category, String.class, received.pendingId())).isEqualTo("TRANSFER");
    }

    private void save(long id, String merchant, String type, String category) throws Exception {
        String amount = jdbc.queryForObject("SELECT amount::text FROM pending_transactions WHERE id = ?", String.class, id);
        mvc.perform(put("/api/v1/pending-transactions/" + id).with(as(ALICE)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"version":%d,"amount":%s,"merchant":"%s","category":"%s",
                         "transactionDate":"%s","transactionType":"%s","paymentMethod":"UPI"}
                        """.formatted(version("pending_transactions", id), amount, merchant, category, NOON, type)))
                .andExpect(status().isOk());
    }

    private String category(long id) {
        return jdbc.queryForObject("SELECT category FROM pending_transactions WHERE id = ?", String.class, id);
    }

    @Test
    void savingAPersonUpdatesTheirOtherWaitingPayments() throws Exception {
        long a = load(ALICE, Alert.of(SMS, "a", "1.00", "Person A", "2026-11-01T10:00:00+05:30")).pendingId();
        long withUpi = load(ALICE, Alert.of(SMS, "b", "2.00", "PERSON A", "2026-11-02T10:00:00+05:30").upi("a@upi")).pendingId();
        long received = load(ALICE, Alert.of(SMS, "c", "3.00", "Person A", "2026-11-03T10:00:00+05:30").credit()).pendingId();
        long mine = load(ALICE, Alert.of(SMS, "d", "4.00", "Person A", "2026-11-04T10:00:00+05:30")).pendingId();
        long other = load(ALICE, Alert.of(SMS, "e", "5.00", "Person B", "2026-11-05T10:00:00+05:30")).pendingId();
        long bobs = load(BOB, Alert.of(SMS, "f", "6.00", "Person A", "2026-11-06T10:00:00+05:30")).pendingId();

        save(mine, "Person A", "DEBIT", "GROCERIES");
        assertThat(category(a)).isEqualTo("GROCERIES");
        assertThat(category(received)).isEqualTo("UNCATEGORIZED");

        // Changing your mind updates what was filled in, but not the payment you saved yourself.
        save(a, "Person A", "DEBIT", "TRANSFER");
        assertThat(category(withUpi)).isEqualTo("TRANSFER");
        assertThat(category(received)).isEqualTo("TRANSFER");
        assertThat(category(mine)).isEqualTo("GROCERIES");
        assertThat(category(other)).isEqualTo("UNCATEGORIZED");
        assertThat(category(bobs)).isEqualTo("UNCATEGORIZED");
    }

    @Test
    void aTransferCanBeLearnedFromMoneyReceivedButARefundCannot() throws Exception {
        long in = load(ALICE, Alert.of(SMS, "a", "1.00", "Person A", "2026-11-01T10:00:00+05:30").credit()).pendingId();
        long out = load(ALICE, Alert.of(SMS, "b", "2.00", "Person A", "2026-11-02T10:00:00+05:30")).pendingId();
        save(in, "Person A", "CREDIT", "SHOPPING");
        assertThat(category(out)).isEqualTo("UNCATEGORIZED");
        save(in, "Person A", "CREDIT", "TRANSFER");
        assertThat(category(out)).isEqualTo("TRANSFER");
    }

    @Test
    void emailThatKeepsFailingIsSkippedButOutagesAreNot() {
        for (int i = 0; i < 5; i++) {
            assertThat(failures.shouldSkip(ALICE, "m1", "PYTHON_EXTRACTION_NETWORK_ERROR")).isFalse();
        }
        assertThat(failures.shouldSkip(ALICE, "m1", "PYTHON_EXTRACTION_HTTP_500")).isFalse();
        assertThat(failures.shouldSkip(ALICE, "m1", "PYTHON_EXTRACTION_HTTP_500")).isFalse();
        assertThat(failures.shouldSkip(ALICE, "m1", "PYTHON_EXTRACTION_HTTP_500")).isTrue();
    }

    @Test
    void anApprovalCanBeUndoneKeepingCorrections() throws Exception {
        long pending = load(ALICE, Alert.of(SMS, "undo", "1.00", "Person A", "2026-11-01T10:00:00+05:30")).pendingId();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/pending-transactions/" + pending + "/approve?version=" + version("pending_transactions", pending))
                .with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        long id = jdbc.queryForObject("SELECT id FROM transactions", Long.class);
        jdbc.update("UPDATE transactions SET amount = 7, category = 'FUEL' WHERE id = ?", id);
        mvc.perform(get("/api/v1/dashboard/recent-transactions?month=2026-11").with(as(ALICE)))
                .andExpect(jsonPath("$.data[0].reviewable").value(true));

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auto-approval/reopen/" + id).with(as(BOB)).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auto-approval/reopen/" + id).with(as(ALICE)).with(csrf())).andExpect(status().isOk());
        assertThat(count("transactions")).isZero();
        assertThat(jdbc.queryForMap("SELECT status, category, amount::text AS amount, transaction_date = '2026-11-01T10:00:00+05:30' AS same_time FROM pending_transactions"))
                .containsEntry("status", "REVIEW_REQUIRED").containsEntry("category", "FUEL")
                .containsEntry("amount", "7.00").containsEntry("same_time", true);

        long manual = transaction(ALICE, "5", "DEBIT", "FUEL", "2026-11-02 10:00");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auto-approval/reopen/" + manual).with(as(ALICE)).with(csrf())).andExpect(status().isNotFound());
        assertThat(count("transactions")).isEqualTo(1);
    }
}
