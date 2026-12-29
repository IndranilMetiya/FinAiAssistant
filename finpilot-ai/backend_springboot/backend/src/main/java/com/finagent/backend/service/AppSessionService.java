package com.finagent.backend.service;

import com.finagent.backend.security.Hashes;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

/** Keeps a phone app signed in. Codes and tokens are stored only as hashes. */
@Service
@RequiredArgsConstructor
public class AppSessionService {
    public static final String PREFIX = "fpa_";
    private static final int MAX_PHONES = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;

    public record Account(String ownerKey, String email, String name, String picture) {}

    /** @param challenge SHA-256 (hex) of a secret that never leaves the app, so a stolen code is useless */
    @Transactional
    public String createCode(String owner, String challenge) {
        jdbc.update("DELETE FROM app_sign_ins WHERE expires_at < CURRENT_TIMESTAMP");
        String code = random();
        jdbc.update("""
                INSERT INTO app_sign_ins (code_hash, owner_key, challenge, expires_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP + INTERVAL '2 minutes')
                """, Hashes.sha256(code), owner, challenge);
        return code;
    }

    /** A code works once, even when the secret is wrong. */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public String exchange(String code, String verifier, String device) {
        if (code == null || code.length() > 100 || verifier == null || verifier.length() > 200) throw refused();
        String owner = jdbc.query("""
                DELETE FROM app_sign_ins WHERE code_hash = ?
                RETURNING owner_key, challenge = ? AND expires_at > CURRENT_TIMESTAMP
                """, (rs, n) -> rs.getBoolean(2) ? rs.getString(1) : null,
                Hashes.sha256(code), Hashes.sha256(verifier)).stream()
                .filter(java.util.Objects::nonNull).findFirst().orElseThrow(AppSessionService::refused);

        jdbc.queryForObject("SELECT id FROM app_users WHERE owner_key = ? FOR UPDATE", Long.class, owner);
        // Signing in on a new phone signs out the one unused for longest.
        jdbc.update("""
                UPDATE device_tokens SET revoked_at = CURRENT_TIMESTAMP WHERE id IN (
                    SELECT id FROM device_tokens WHERE owner_key = ? AND kind = 'APP' AND revoked_at IS NULL
                    ORDER BY COALESCE(last_used_at, created_at) DESC OFFSET ?)
                """, owner, MAX_PHONES - 1);
        String label = device == null || device.isBlank() ? "Phone" : device.strip();
        String token = PREFIX + random();
        jdbc.update("INSERT INTO device_tokens (owner_key, name, token_hash, kind) VALUES (?, ?, ?, 'APP')",
                owner, "FinPilot app on " + label.substring(0, Math.min(label.length(), 60)), Hashes.sha256(token));
        return token;
    }

    /** Signs out phones that have not been used for 90 days. */
    public Optional<Account> authenticate(String token) {
        if (token == null || !token.startsWith(PREFIX) || token.length() > 100) return Optional.empty();
        return jdbc.query("""
                UPDATE device_tokens d SET last_used_at = CURRENT_TIMESTAMP FROM app_users u
                WHERE d.token_hash = ? AND d.kind = 'APP' AND d.revoked_at IS NULL AND u.owner_key = d.owner_key
                  AND COALESCE(d.last_used_at, d.created_at) > CURRENT_TIMESTAMP - INTERVAL '90 days'
                RETURNING u.owner_key, u.email, u.name, u.picture
                """, (rs, n) -> new Account(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)),
                Hashes.sha256(token)).stream().findFirst();
    }

    public void signOut(String token) {
        jdbc.update("UPDATE device_tokens SET revoked_at = CURRENT_TIMESTAMP WHERE token_hash = ? AND revoked_at IS NULL",
                Hashes.sha256(token));
    }

    private static String random() {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    private static ResponseStatusException refused() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "This sign-in has expired. Please sign in again.");
    }
}
