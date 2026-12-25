package com.finagent.backend.dto.response;

public record GmailSyncRunResponse(

        String status,

        int scanned,

        int importedForReview,

        int duplicates,

        int unsupported,

        int failed

) {}