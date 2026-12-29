package com.finagent.backend.service;

import com.finagent.backend.security.Hashes;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/** Tokens that let a phone send SMS and nothing else. Each is shown once and stored only as a hash. */
@Service
@RequiredArgsConstructor
public class DeviceTokenService {
    private static final String PREFIX = "fpd_";
    private static final int MAX_DEVICES = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;

    public record Device(Long id, String name, OffsetDateTime createdAt, OffsetDateTime lastUsedAt) {}
    public record Created(Long id, String name, String token) {}

    public List<Device> list(String owner) {
        return jdbc.query("""
                SELECT id, name, created_at, last_used_at FROM device_tokens
                WHERE owner_key = ? AND revoked_at IS NULL ORDER BY id DESC
                """, (rs, n) -> new Device(rs.getLong(1), rs.getString(2),
                rs.getObject(3, OffsetDateTime.class), rs.getObject(4, OffsetDateTime.class)), owner);
    }

    @Transactional
    public Created create(String owner, String name) {
        String label = name == null ? "" : name.strip();
        if (label.isEmpty() || label.length() > 80) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a device name of up to 80 characters");
        }
        jdbc.queryForObject("SELECT id FROM app_users WHERE owner_key = ? FOR UPDATE", Long.class, owner);
        if (list(owner).size() >= MAX_DEVICES) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Remove a device before adding another");
        }
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Long id = jdbc.queryForObject("""
                INSERT INTO device_tokens (owner_key, name, token_hash) VALUES (?, ?, ?) RETURNING id
                """, Long.class, owner, label, Hashes.sha256(token));
        return new Created(id, label, token);
    }

    public void revoke(String owner, long id) {
        if (jdbc.update("""
                UPDATE device_tokens SET revoked_at = CURRENT_TIMESTAMP
                WHERE id = ? AND owner_key = ? AND revoked_at IS NULL
                """, id, owner) != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Device not found");
        }
    }

    /** Returns the account that owns a valid token. */
    public Optional<String> authenticate(String token) {
        if (token == null || !token.startsWith(PREFIX) || token.length() > 100) return Optional.empty();
        return jdbc.query("""
                UPDATE device_tokens SET last_used_at = CURRENT_TIMESTAMP
                WHERE token_hash = ? AND revoked_at IS NULL RETURNING owner_key
                """, (rs, n) -> rs.getString(1), Hashes.sha256(token)).stream().findFirst();
    }
}
