package com.finagent.backend.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.GeneralSecurityException;
import java.util.Base64;

@Component
public class TokenEncryptionService {

    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH = 128;

    private final SecretKeySpec secretKey;

    private final SecureRandom secureRandom =
            new SecureRandom();

    public TokenEncryptionService(
            @Value("${finpilot.security.token-encryption-key}")
            String encryptionKey) {

        byte[] decodedKey =
                Base64.getDecoder().decode(encryptionKey);

        if (decodedKey.length != 32) {
            throw new IllegalStateException(
                    "Encryption key must be 32 bytes"
            );
        }

        this.secretKey =
                new SecretKeySpec(decodedKey, "AES");
    }

    private static final String GMAIL_TOKEN = "gmail-refresh";

    public String encrypt(String token, Long userId) {
        return encrypt(token, GMAIL_TOKEN, userId);
    }

    /** The purpose is bound to the result, so a value cannot be moved to another field or user. */
    public String encrypt(String token, String purpose, Long userId) {

        try {

            byte[] iv = new byte[IV_LENGTH];

            secureRandom.nextBytes(iv);

            Cipher cipher =
                    Cipher.getInstance("AES/GCM/NoPadding");

            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    secretKey,
                    new GCMParameterSpec(TAG_LENGTH, iv)
            );

            cipher.updateAAD(getAssociatedData(purpose, userId));

            byte[] encrypted = cipher.doFinal(
                    token.getBytes(StandardCharsets.UTF_8)
            );

            byte[] combined = ByteBuffer
                    .allocate(iv.length + encrypted.length)
                    .put(iv)
                    .put(encrypted)
                    .array();

            return "v1." + Base64.getEncoder()
                    .encodeToString(combined);

        } catch (GeneralSecurityException exception) {

            throw new IllegalStateException(
                    "Token encryption failed"
            );
        }
    }

    public String decrypt(String encryptedToken, Long userId) {
        return decrypt(encryptedToken, GMAIL_TOKEN, userId);
    }

    public String decrypt(String encryptedToken, String purpose, Long userId) {

        try {

            if (encryptedToken == null
                    || !encryptedToken.startsWith("v1.")) {

                throw new IllegalArgumentException(
                        "Unsupported encrypted token format"
                );
            }

            byte[] combined = Base64.getDecoder()
                    .decode(encryptedToken.substring(3));

            if (combined.length < IV_LENGTH + 16) {
                throw new IllegalArgumentException(
                        "Invalid encrypted token"
                );
            }

            ByteBuffer buffer = ByteBuffer.wrap(combined);

            byte[] iv = new byte[IV_LENGTH];

            buffer.get(iv);

            byte[] encrypted = new byte[buffer.remaining()];

            buffer.get(encrypted);

            Cipher cipher =
                    Cipher.getInstance("AES/GCM/NoPadding");

            cipher.init(
                    Cipher.DECRYPT_MODE,
                    secretKey,
                    new GCMParameterSpec(TAG_LENGTH, iv)
            );

            cipher.updateAAD(getAssociatedData(purpose, userId));

            byte[] decrypted = cipher.doFinal(encrypted);

            return new String(
                    decrypted,
                    StandardCharsets.UTF_8
            );

        } catch (GeneralSecurityException
                 | IllegalArgumentException exception) {

            throw new IllegalStateException(
                    "Token decryption failed"
            );
        }
    }

    private byte[] getAssociatedData(String purpose, Long userId) {

        return ("finpilot:" + purpose + ":v1:" + userId)
                .getBytes(StandardCharsets.UTF_8);
    }
}