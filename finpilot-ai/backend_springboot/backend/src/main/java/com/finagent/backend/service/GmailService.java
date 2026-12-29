package com.finagent.backend.service;

import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.GmailMessageListResponse;

public interface GmailService {


    GmailMessageDetailsResponse getMessageDetails(
            String accessToken,
            String messageId
    );

    GmailMessageListResponse getMessages(
            String accessToken,
            int limit,
            String query,
            String pageToken
    );
}