package com.finagent.backend.dto.response;


import java.util.List;

public record GmailMessageListResponse(
        List<GmailMessage> messages,
        String nextPageToken,
        Long resultSizeEstimate
) {
    public record GmailMessage(
            String id,
            String threadId
    ) {}
}
