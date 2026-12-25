package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.security.AdminAuthorization;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/gmail-sync-runs")
@RequiredArgsConstructor
public class AdminGmailSyncRunController {

    private final JdbcTemplate jdbcTemplate;

    private final AdminAuthorization adminAuthorization;


    public record SyncRun(

            Long id,
            Long userId,
            String triggerType,
            String status,

            OffsetDateTime startedAt,
            OffsetDateTime finishedAt,

            Integer scanned,
            Integer importedForReview,
            Integer duplicates,
            Integer unsupported,
            Integer failed,
            Integer autoApproved

    ) {}


    @GetMapping
    public ResponseEntity<ApiResponse<List<SyncRun>>> getRuns(

            Authentication authentication,

            @RequestParam(defaultValue = "50")
            int limit) {

        if (authentication == null
                || !adminAuthorization.isSuperAdmin(authentication)) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Super Admin access required"
            );
        }

        if (limit < 1 || limit > 100) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Limit must be between 1 and 100"
            );
        }

        List<SyncRun> runs = jdbcTemplate.query("""
                SELECT id,
                       user_id,
                       trigger_type,
                       status,
                       started_at,
                       finished_at,
                       scanned,
                       imported_for_review,
                       duplicates,
                       unsupported,
                       failed,
                       auto_approved
                FROM public.gmail_sync_runs
                ORDER BY id DESC
                LIMIT ?
                """,
                (rs, rowNum) -> new SyncRun(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        rs.getString("trigger_type"),
                        rs.getString("status"),
                        rs.getObject(
                                "started_at",
                                OffsetDateTime.class
                        ),
                        rs.getObject(
                                "finished_at",
                                OffsetDateTime.class
                        ),
                        rs.getObject("scanned", Integer.class),
                        rs.getObject(
                                "imported_for_review",
                                Integer.class
                        ),
                        rs.getObject("duplicates", Integer.class),
                        rs.getObject("unsupported", Integer.class),
                        rs.getObject("failed", Integer.class),
                        rs.getObject("auto_approved", Integer.class)
                ),
                limit
        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse.<List<SyncRun>>builder()
                                .success(true)
                                .message("Gmail sync runs retrieved")
                                .data(runs)
                                .build()
                );
    }
}