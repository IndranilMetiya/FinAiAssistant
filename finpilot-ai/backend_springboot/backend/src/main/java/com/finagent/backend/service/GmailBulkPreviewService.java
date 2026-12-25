package com.finagent.backend.service;

import com.finagent.backend.client.RuleOnlyAiClient;
import com.finagent.backend.dto.response.ExtractedTransactionResponse;
import com.finagent.backend.dto.response.GmailBulkPreviewResponse;
import com.finagent.backend.dto.response.GmailMessageDetailsResponse;
import com.finagent.backend.dto.response.GmailMessageListResponse;

import com.finagent.backend.entity.enums.SourceType;
import com.finagent.backend.repository.TransactionRepository;
import com.finagent.backend.repository.PendingTransactionRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class GmailBulkPreviewService {

    private final GmailService gmailService;

    private final RuleOnlyAiClient ruleOnlyAiClient;

    private final TransactionRepository transactionRepository;

    private final PendingTransactionRepository pendingTransactionRepository;

    private static final String GMAIL_QUERY =
            "from:credit_cards@icici.bank.in " +
                    "subject:\"Transaction alert\" newer_than:90d";


    public GmailBulkPreviewResponse preview(
            String accessToken,
            OidcUser user,
            int limit,
            String pageToken) {

        String ownerKey =
                user.getIdToken().getIssuer().toString()
                        + "|" + user.getSubject();

        GmailMessageListResponse page =
                gmailService.getMessages(
                        accessToken,
                        limit,
                        GMAIL_QUERY,
                        pageToken
                );

        if (page == null) {
            throw new RestClientException(
                    "Empty Gmail response"
            );
        }

        List<GmailMessageListResponse.GmailMessage> messages =
                page.messages() == null
                        ? List.of()
                        : page.messages();

        List<GmailBulkPreviewResponse.Item> items =
                new ArrayList<>();

        Set<String> seenMessageIds = new HashSet<>();

        int previewed = 0;
        int duplicates = 0;
        int unsupported = 0;
        int failed = 0;

        for (var message : messages) {

            String messageId = message.id();

            if (messageId == null || messageId.isBlank()) {

                failed++;

                items.add(new GmailBulkPreviewResponse.Item(
                        messageId,
                        "FAILED",
                        "Missing message ID",
                        null
                ));

                continue;
            }

            // Check for existing transactions

            boolean alreadyExists =
                    !seenMessageIds.add(messageId)

                            || transactionRepository
                            .findByOwnerKeyAndSourceAndSourceMessageId(
                                    ownerKey,
                                    SourceType.GMAIL,
                                    messageId
                            ).isPresent()

                            || pendingTransactionRepository
                            .findByOwnerKeyAndSourceAndSourceMessageId(
                                    ownerKey,
                                    SourceType.GMAIL,
                                    messageId
                            ).isPresent();

            if (alreadyExists) {

                duplicates++;

                items.add(new GmailBulkPreviewResponse.Item(
                        messageId,
                        "SKIPPED_DUPLICATE",
                        "Message already exists",
                        null
                ));

                continue;
            }

            try {

                GmailMessageDetailsResponse email =
                        gmailService.getMessageDetails(
                                accessToken,
                                messageId
                        );

                if (email == null ||
                        !messageId.equals(email.id())) {

                    throw new RestClientException(
                            "Invalid Gmail response"
                    );
                }

                if (email.body() == null ||
                        email.body().isBlank() ||
                        email.body().length() > 50000 ||
                        email.sender() == null ||
                        email.subject() == null ||
                        email.date() == null) {

                    unsupported++;

                    items.add(new GmailBulkPreviewResponse.Item(
                            messageId,
                            "UNSUPPORTED",
                            "Missing or unsupported email content",
                            null
                    ));

                    continue;
                }

                ExtractedTransactionResponse transaction =
                        ruleOnlyAiClient.extractTransaction(email);

                if (!messageId.equals(
                        transaction.sourceMessageId())) {

                    throw new RestClientException(
                            "Transaction source mismatch"
                    );
                }

                previewed++;

                items.add(new GmailBulkPreviewResponse.Item(
                        messageId,
                        "PREVIEWED",
                        null,
                        transaction
                ));

            } catch (
                    HttpClientErrorException.UnprocessableEntity ex
            ) {

                unsupported++;

                items.add(new GmailBulkPreviewResponse.Item(
                        messageId,
                        "UNSUPPORTED",
                        "Transaction format not supported",
                        null
                ));

            } catch (RestClientException |
                     IllegalArgumentException ex) {

                failed++;

                items.add(new GmailBulkPreviewResponse.Item(
                        messageId,
                        "FAILED",
                        "Email processing failed",
                        null
                ));
            }
        }

        return new GmailBulkPreviewResponse(
                messages.size(),
                previewed,
                duplicates,
                unsupported,
                failed,
                page.nextPageToken(),
                page.resultSizeEstimate(),
                items
        );
    }
}