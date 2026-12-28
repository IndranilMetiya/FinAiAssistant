package com.finagent.backend;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import static org.assertj.core.api.Assertions.assertThat;

class MigrationTest {

    @Test
    void existingDatabaseIsAdoptedWithoutLosingData() throws Exception {
        try (var postgres = EmbeddedPostgres.start()) {
            var db = new JdbcTemplate(postgres.getPostgresDatabase());
            // A database that was created before Flyway was added.
            try (var connection = postgres.getPostgresDatabase().getConnection()) {
                ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/V1__baseline.sql"));
            }
            db.update("""
                    INSERT INTO app_users (owner_key, email, role, created_at, last_seen_at)
                    VALUES ('google|a', 'a@example.com', 'USER', NOW(), NOW())
                    """);
            db.update("""
                    INSERT INTO transactions (owner_key, amount, transaction_type, category, merchant, transaction_date,
                        payment_method, source, source_message_id, synthetic, transaction_time_source)
                    VALUES ('google|a', 125.50, 'DEBIT', 'GROCERIES', 'Shop', '2026-12-01 10:00', 'UPI', 'GMAIL', 'm1',
                        FALSE, 'BANK_REPORTED')
                    """);
            db.update("""
                    INSERT INTO pending_transactions (owner_key, amount, currency, transaction_type, category, merchant,
                        transaction_date, payment_method, source, source_message_id, extraction_method, status,
                        synthetic, transaction_time_source, approved_transaction_id, created_at)
                    SELECT 'google|a', 125.50, 'INR', 'DEBIT', 'GROCERIES', 'Shop', '2026-12-01 10:00+05:30', 'UPI',
                        'GMAIL', 'm1', 'RULE_BASED', 'APPROVED', FALSE, 'BANK_REPORTED', id, NOW() FROM transactions
                    """);

            var result = Flyway.configure().dataSource(postgres.getPostgresDatabase())
                    .baselineOnMigrate(true).baselineVersion("1").load().migrate();

            assertThat(result.migrationsExecuted).isEqualTo(3);
            assertThat(db.queryForMap("SELECT category, merchant, version FROM transactions"))
                    .containsEntry("category", "GROCERIES").containsEntry("merchant", "Shop")
                    .containsEntry("version", 0L);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pending_transactions", Long.class)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT source_event_id FROM transaction_sources", String.class)).isEqualTo("m1");
        }
    }
}
