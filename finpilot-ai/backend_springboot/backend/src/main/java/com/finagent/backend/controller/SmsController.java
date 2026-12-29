package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.security.CurrentAccount;
import com.finagent.backend.service.DeviceTokenService;
import com.finagent.backend.service.SmsImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class SmsController {
    private final SmsImportService sms;
    private final DeviceTokenService devices;
    private final CurrentAccount account;

    /** receivedAt: ISO 8601 with a time zone. messageId: optional, unique per message on the phone. */
    public record SmsRequest(String body, String sender, String receivedAt, String messageId) {}
    public record DeviceRequest(String name) {}

    // Signed-in web user pasting a message.
    @PostMapping("/sms/import")
    public ResponseEntity<ApiResponse<SmsImportService.Result>> paste(
            @AuthenticationPrincipal OidcUser user, @RequestBody SmsRequest request) {
        var result = sms.importMessage(account.ownerKey(user), request.sender(), request.body(),
                parse(request.receivedAt()), request.messageId());
        return ok(result.message(), result);
    }

    // Phone. Authenticated by device token in SecurityConfig, not by a browser session.
    @PostMapping("/ingest/sms")
    public ResponseEntity<ApiResponse<SmsImportService.Status>> ingest(
            Authentication device, @RequestBody SmsRequest request) {
        Instant received = parse(request.receivedAt());
        var result = sms.importMessage(device.getName(), request.sender(), request.body(),
                received == null ? Instant.now() : received, request.messageId());
        return ok(result.message(), result.status());
    }

    @GetMapping("/devices")
    public ResponseEntity<ApiResponse<List<DeviceTokenService.Device>>> list(@AuthenticationPrincipal OidcUser user) {
        return ok("Devices", devices.list(account.ownerKey(user)));
    }

    @PostMapping("/devices")
    public ResponseEntity<ApiResponse<DeviceTokenService.Created>> create(
            @AuthenticationPrincipal OidcUser user, @RequestBody DeviceRequest request) {
        return ok("Copy this token now. It is not shown again.",
                devices.create(account.ownerKey(user), request.name()));
    }

    @DeleteMapping("/devices/{id}")
    public ResponseEntity<ApiResponse<Boolean>> revoke(@AuthenticationPrincipal OidcUser user, @PathVariable long id) {
        devices.revoke(account.ownerKey(user), id);
        return ok("Device removed", true);
    }

    private static Instant parse(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value.strip()).toInstant();
        } catch (DateTimeException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "receivedAt must look like 2026-12-10T12:30:00+05:30");
        }
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message(message).data(data).build());
    }
}
