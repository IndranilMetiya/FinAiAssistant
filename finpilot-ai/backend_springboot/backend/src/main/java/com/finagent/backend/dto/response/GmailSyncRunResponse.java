package com.finagent.backend.dto.response;

public record GmailSyncRunResponse(

        String status,

        int scanned,

        int importedForReview,

        int duplicates,

        int unsupported,

        int failed,

        int autoApproved

) {

    // Backward compatibility for existing callers
    public GmailSyncRunResponse(
            String status,
            int scanned,
            int importedForReview,
            int duplicates,
            int unsupported,
            int failed) {

        this(
                status,
                scanned,
                importedForReview,
                duplicates,
                unsupported,
                failed,
                0
        );
    }
}