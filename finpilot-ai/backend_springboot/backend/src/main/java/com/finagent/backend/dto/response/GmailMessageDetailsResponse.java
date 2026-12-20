package com.finagent.backend.dto.response;

public record GmailMessageDetailsResponse(
        String id,
        String threadId,
        String sender,
        String subject,
        String date,
        String body
) {}