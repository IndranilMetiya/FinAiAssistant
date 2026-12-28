package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.security.CurrentAccount;
import com.finagent.backend.service.GmailBulkImportService;
import com.finagent.backend.service.GmailSyncService;
import com.finagent.backend.service.StatementEmailService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.DateTimeException;
import java.time.YearMonth;
import java.time.ZoneId;

/** Fetches a month the user chooses. Sync now covers only the current one. */
@RestController
@RequestMapping("/api/v1/past-months/{month}")
@RequiredArgsConstructor
public class PastMonthController {
    private final GmailSyncService gmail;
    private final GmailBulkImportService alerts;
    private final StatementEmailService statements;
    private final CurrentAccount account;

    /** Payments and investment confirmations found on one page of emails. */
    public record AlertPage(int scanned, int review, int autoApproved, int alreadyRecorded, int investments,
                            int failed, String nextPageToken) {}

    @PostMapping("/alerts")
    public ResponseEntity<ApiResponse<AlertPage>> alerts(@AuthenticationPrincipal OidcUser user, @PathVariable String month,
                                                         @RequestParam(required = false) String pageToken) {
        String owner = account.ownerKey(user);
        YearMonth chosen = parse(month);
        if (pageToken != null && pageToken.length() > 2048) throw bad("Invalid page token");
        var page = gmail.withAccess(owner, token -> alerts.importMonth(token, owner, chosen, pageToken));
        int investments = (int) page.items().stream().filter(i -> "INVESTMENT_NOTICE".equals(i.status())).count();
        return ok(new AlertPage(page.scanned(), page.importedForReview(), page.autoApproved(), page.duplicates(),
                investments, page.failed(), page.nextPageToken()));
    }

    @PostMapping("/statements")
    public ResponseEntity<ApiResponse<StatementEmailService.Collected>> statements(
            @AuthenticationPrincipal OidcUser user, @PathVariable String month) {
        String owner = account.ownerKey(user);
        YearMonth chosen = parse(month);
        return ok(gmail.withAccess(owner, token -> statements.collectMonth(owner, token, chosen)));
    }

    private static YearMonth parse(String value) {
        try {
            YearMonth month = YearMonth.parse(value);
            if (month.getYear() >= 2004 && month.isBefore(YearMonth.now(ZoneId.of("Asia/Kolkata")))) return month;
        } catch (DateTimeException ex) {
            // Reported below.
        }
        throw bad("Choose a past month");
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message("Completed").data(data).build());
    }
}
