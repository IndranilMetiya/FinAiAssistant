package com.finagent.backend.dto.response;

import java.util.List;

public record GmailBulkImportResponse(

        int scanned,

        int importedForReview,

        int duplicates,

        int unsupported,

        int failed,

        String nextPageToken,

        Long resultSizeEstimate,

        List<Item> items,

        int autoApproved

) {

    // Backward compatibility
    public GmailBulkImportResponse(
            int scanned,
            int importedForReview,
            int duplicates,
            int unsupported,
            int failed,
            String nextPageToken,
            Long resultSizeEstimate,
            List<Item> items) {

        this(
                scanned,
                importedForReview,
                duplicates,
                unsupported,
                failed,
                nextPageToken,
                resultSizeEstimate,
                items,
                0
        );
    }

    public record Item(

            String messageId,

            String status,

            Long pendingTransactionId,

            String reason

    ) {}
}