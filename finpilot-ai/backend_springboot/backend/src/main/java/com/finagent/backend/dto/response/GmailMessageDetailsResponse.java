package com.finagent.backend.dto.response;

public record GmailMessageDetailsResponse(

        String id,

        String threadId,

        String sender,

        String subject,

        String date,

        String body,

        Long receivedAtEpochMillis

) {

    // Keep compatibility with existing synthetic tests
    public GmailMessageDetailsResponse(
            String id,
            String threadId,
            String sender,
            String subject,
            String date,
            String body) {

        this(
                id,
                threadId,
                sender,
                subject,
                date,
                body,
                null
        );
    }
}