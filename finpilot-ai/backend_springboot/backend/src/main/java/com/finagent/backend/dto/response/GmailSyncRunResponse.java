package com.finagent.backend.dto.response;

public record GmailSyncRunResponse(

        String status,

        int scanned,

        int importedForReview,

        int duplicates,

        int unsupported,

        int failed,

        int autoApproved,

        // Statement PDFs opened in this run, and the payments they added
        int statementsRead,

        int statementPayments,

        // Payments of earlier months in those statements, not added
        int earlierPayments

) {

    public GmailSyncRunResponse(
            String status,
            int scanned,
            int importedForReview,
            int duplicates,
            int unsupported,
            int failed,
            int autoApproved) {

        this(status, scanned, importedForReview, duplicates, unsupported, failed, autoApproved, 0, 0, 0);
    }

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