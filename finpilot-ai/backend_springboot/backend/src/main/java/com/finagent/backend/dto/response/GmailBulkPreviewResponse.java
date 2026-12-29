package com.finagent.backend.dto.response;

import java.util.List;

public record GmailBulkPreviewResponse(

        int scanned,

        int previewed,

        int duplicates,

        int unsupported,

        int failed,

        String nextPageToken,

        Long resultSizeEstimate,

        List<Item> items

) {

    public record Item(

            String messageId,

            String status,

            String reason,

            ExtractedTransactionResponse transaction

    ) {}
}