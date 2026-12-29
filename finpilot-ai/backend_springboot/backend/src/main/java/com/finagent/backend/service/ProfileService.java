package com.finagent.backend.service;

import com.finagent.backend.security.TokenEncryptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Optional personal details, used only to open the user's own statements.
 * Values are encrypted at rest, masked when shown, and never logged.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProfileService {
    private static final int MAX_SAVED = 20;

    private final JdbcTemplate jdbc;
    private final TokenEncryptionService encryption;
    private final AutoApprovalService accounts;

    public record SavedPassword(long id, String label, OffsetDateTime createdAt) {}

    /** Phone, birth date and PAN are masked. */
    public record View(String name, String phone, String birthDate, String pan, List<SavedPassword> savedPasswords) {}

    /** A missing field keeps its value; an empty one removes it. */
    public record Update(String name, String phone, String birthDate, String pan) {
        @Override public String toString() { return "Update[REDACTED]"; }
    }

    private record Details(String name, String phone, LocalDate birthDate, String pan) {
        @Override public String toString() { return "Details[REDACTED]"; }
    }

    public View view(String owner) {
        long user = userId(owner);
        Details d = details(user);
        return new View(d.name(),
                d.phone() == null ? null : "••••••" + d.phone().substring(6),
                d.birthDate() == null ? null : "••/••/" + d.birthDate().getYear(),
                d.pan() == null ? null : "••••••" + d.pan().substring(6),
                jdbc.query("""
                        SELECT id, label, created_at FROM statement_passwords WHERE user_id = ? ORDER BY id DESC
                        """, (rs, n) -> new SavedPassword(rs.getLong(1), rs.getString(2),
                        rs.getObject(3, OffsetDateTime.class)), user));
    }

    @Transactional
    public void update(String owner, Update u) {
        String name = clean(u.name()), phone = clean(u.phone()), born = clean(u.birthDate()), pan = clean(u.pan());
        if (filled(name) && !name.matches("[\\p{L}\\p{M}][\\p{L}\\p{M} .'-]{0,119}")) throw bad("Enter your name using letters only");
        if (filled(phone)) {
            phone = phone.replaceAll("[\\s()-]", "").replaceFirst("^(?:\\+?91|0)(?=\\d{10}$)", "");
            if (!phone.matches("[6-9]\\d{9}")) throw bad("Enter a 10 digit Indian mobile number");
        }
        if (filled(pan)) {
            pan = pan.replaceAll("\\s", "").toUpperCase(Locale.ROOT);
            if (!pan.matches("[A-Z]{5}\\d{4}[A-Z]")) throw bad("Enter the PAN as printed, for example ABCDE1234F");
        }
        if (filled(born)) {
            try {
                LocalDate date = LocalDate.parse(born);
                if (date.getYear() < 1900 || !date.isBefore(LocalDate.now(ZoneId.of("Asia/Kolkata")))) throw bad("Enter a valid date of birth");
            } catch (DateTimeException ex) {
                throw bad("Enter a valid date of birth");
            }
        }
        long user = accounts.lockOwner(owner);
        jdbc.update("INSERT INTO user_profiles (user_id) VALUES (?) ON CONFLICT DO NOTHING", user);
        save(user, "name", name);
        save(user, "phone", phone);
        save(user, "birth_date", born);
        save(user, "pan", pan);
        jdbc.update("UPDATE user_profiles SET updated_at = CURRENT_TIMESTAMP WHERE user_id = ?", user);
    }

    /** Saved passwords first, then the patterns banks build from the profile. */
    public Set<String> passwords(String owner) {
        long user = userId(owner);
        Set<String> all = new LinkedHashSet<>(saved(user));
        Details d = details(user);
        String name = d.name() != null ? d.name()
                : jdbc.queryForObject("SELECT name FROM app_users WHERE id = ?", String.class, user);
        all.addAll(StatementPasswords.candidates(name, d.phone(), d.birthDate(), d.pan(), cards(owner)));
        return all;
    }

    // Some banks end a card statement's password with the card's last four digits, known from its alerts.
    private List<String> cards(String owner) {
        return jdbc.queryForList("""
                SELECT account_last4 FROM pending_transactions
                WHERE owner_key = ? AND synthetic = FALSE AND account_last4 ~ '^[0-9]{4}$'
                GROUP BY account_last4 ORDER BY MAX(id) DESC LIMIT 8
                """, String.class, owner);
    }

    @Transactional
    public void remember(String owner, String label, String password) {
        long user = accounts.lockOwner(owner);
        if (saved(user).contains(password)) return;
        jdbc.update("INSERT INTO statement_passwords (user_id, label, password_ciphertext) VALUES (?, ?, ?)",
                user, label, encryption.encrypt(password, "statement-password", user));
        jdbc.update("""
                DELETE FROM statement_passwords WHERE user_id = ? AND id NOT IN
                    (SELECT id FROM statement_passwords WHERE user_id = ? ORDER BY id DESC LIMIT ?)
                """, user, user, MAX_SAVED);
    }

    public void forget(String owner, long id) {
        if (jdbc.update("DELETE FROM statement_passwords WHERE id = ? AND user_id = ?", id, userId(owner)) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Saved password not found");
        }
    }

    private List<String> saved(long user) {
        List<String> all = new ArrayList<>();
        for (String text : jdbc.queryForList(
                "SELECT password_ciphertext FROM statement_passwords WHERE user_id = ? ORDER BY id DESC", String.class, user)) {
            String password = open(text, "statement-password", user);
            if (password != null) all.add(password);
        }
        return all;
    }

    private Details details(long user) {
        return jdbc.query("SELECT * FROM user_profiles WHERE user_id = ?", (rs, n) -> {
            String born = open(rs.getString("birth_date_ciphertext"), "profile-birth_date", user);
            return new Details(open(rs.getString("name_ciphertext"), "profile-name", user),
                    open(rs.getString("phone_ciphertext"), "profile-phone", user),
                    born == null ? null : LocalDate.parse(born),
                    open(rs.getString("pan_ciphertext"), "profile-pan", user));
        }, user).stream().findFirst().orElse(new Details(null, null, null, null));
    }

    /** A value encrypted with a lost key counts as missing, so it can be entered again. */
    private String open(String ciphertext, String purpose, long user) {
        if (ciphertext == null) return null;
        try {
            return encryption.decrypt(ciphertext, purpose, user);
        } catch (IllegalStateException ex) {
            log.warn("PROFILE_VALUE_UNREADABLE: field={}", purpose);
            return null;
        }
    }

    // The column name only ever comes from the fixed names above.
    private void save(long user, String field, String value) {
        if (value == null) return;
        jdbc.update("UPDATE user_profiles SET " + field + "_ciphertext = ? WHERE user_id = ?",
                value.isEmpty() ? null : encryption.encrypt(value, "profile-" + field, user), user);
    }

    private long userId(String owner) {
        return jdbc.queryForObject("SELECT id FROM app_users WHERE owner_key = ?", Long.class, owner);
    }

    private static String clean(String value) { return value == null ? null : value.strip(); }
    private static boolean filled(String value) { return value != null && !value.isEmpty(); }
    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
