package com.finagent.backend;

import com.finagent.backend.client.RuleOnlyAiClient;
import com.finagent.backend.dto.response.HybridExtractionResponse;
import com.finagent.backend.dto.response.TransactionCandidateResponse;
import com.finagent.backend.entity.enums.PaymentMethod;
import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.entity.enums.TransactionTimeSource;
import com.finagent.backend.entity.enums.TransactionType;
import com.finagent.backend.service.BankAlertVerificationService;
import com.finagent.backend.service.SmartTransactionImportService;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;

/** Runs against a throwaway PostgreSQL, never the developer's own database. */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class DatabaseTest {
    protected static final EmbeddedPostgres POSTGRES = start();
    protected static final String ALICE = "https://accounts.google.com|alice";
    protected static final String BOB = "https://accounts.google.com|bob";

    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected MockMvc mvc;
    @Autowired protected SmartTransactionImportService imports;
    @MockitoBean protected RuleOnlyAiClient extraction;

    private static EmbeddedPostgres start() {
        try {
            return EmbeddedPostgres.start();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @DynamicPropertySource
    static void isolate(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "postgres");
        registry.add("spring.jpa.show-sql", () -> "false");
        registry.add("spring.security.oauth2.client.registration.google.client-id", () -> "test");
        registry.add("spring.security.oauth2.client.registration.google.client-secret", () -> "test");
        registry.add("finpilot.security.token-encryption-key",
                () -> java.util.Base64.getEncoder().encodeToString(new byte[32]));
        registry.add("finpilot.gmail.sync.scheduler-enabled", () -> "false");
        registry.add("finpilot.ai-service.base-url", () -> "http://127.0.0.1:1");
    }

    @BeforeEach
    void resetAccounts() {
        jdbc.execute("TRUNCATE app_users, transactions, pending_transactions, merchant_category_preferences CASCADE");
        for (String owner : new String[]{ALICE, BOB}) {
            jdbc.update("""
                    INSERT INTO app_users (owner_key, email, name, role, created_at, last_seen_at)
                    VALUES (?, ?, 'Test', 'USER', NOW(), NOW())
                    """, owner, owner.substring(owner.indexOf('|') + 1) + "@example.com");
        }
    }

    protected static RequestPostProcessor as(String owner) {
        return oidcLogin().idToken(token -> token
                .issuer("https://accounts.google.com").subject(owner.substring(owner.indexOf('|') + 1))
                .claim("email", owner.substring(owner.indexOf('|') + 1) + "@example.com").claim("name", "Test"));
    }

    protected record Alert(SourceType source, String id, String amount, String merchant, String date,
                           TransactionType type, String category, String upi, String reference, String last4) {
        static Alert of(SourceType source, String id, String amount, String merchant, String date) {
            return new Alert(source, id, amount, merchant, date, TransactionType.DEBIT, "UNCATEGORIZED", null, null, null);
        }
        Alert ref(String value) {
            return new Alert(source, id, amount, merchant, date, type, category, upi, value, last4);
        }
        Alert upi(String value) {
            return new Alert(source, id, amount, merchant, date, type, category, value, reference, last4);
        }
        Alert last4(String value) {
            return new Alert(source, id, amount, merchant, date, type, category, upi, reference, value);
        }
        Alert credit() {
            return new Alert(source, id, amount, merchant, date, TransactionType.CREDIT, category, upi, reference, last4);
        }
    }

    protected SmartTransactionImportService.ImportResult load(String owner, Alert a) {
        return imports.importCandidate(owner, new TransactionCandidateResponse(a.id(), new BigDecimal(a.amount()), "INR",
                        a.merchant(), OffsetDateTime.parse(a.date()), a.type(), PaymentMethod.UPI, a.source(),
                        a.category(), "RULE_BASED", "REVIEW_REQUIRED", TransactionTimeSource.BANK_REPORTED,
                        a.upi(), a.reference(), a.last4()), "MATCHED",
                BankAlertVerificationService.Verification.unverified("TEST"));
    }

    protected static HybridExtractionResponse extracted(String id, String amount, String merchant,
                                                        String date, String reference) {
        return new HybridExtractionResponse("RULE_BASED", "EXTRACTED",
                new HybridExtractionResponse.TransactionData(true, id, amount, "INR", merchant, date, "DEBIT", "UPI",
                        "SMS", "BANK_REPORTED", null, reference, null),
                "PASSED", java.util.List.of(), "MATCHED", "UNCATEGORIZED", "LOCAL_RULE");
    }

    protected long count(String sql, Object... args) {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM " + sql, Long.class, args);
        return value == null ? 0 : value;
    }

    protected Long version(String table, long id) {
        return jdbc.queryForObject("SELECT version FROM " + table + " WHERE id = ?", Long.class, id);
    }

    protected long transaction(String owner, String amount, String type, String category, String date) {
        Long id = jdbc.queryForObject("""
                INSERT INTO transactions (owner_key, amount, transaction_type, category, merchant, transaction_date,
                                          payment_method, source, source_message_id, synthetic, transaction_time_source)
                VALUES (?, ?::numeric, ?, ?, 'Shop', ?::timestamp, 'UPI', 'GMAIL', gen_random_uuid()::text, FALSE, 'BANK_REPORTED')
                RETURNING id
                """, Long.class, owner, amount, type, category, date);
        return id;
    }
}
