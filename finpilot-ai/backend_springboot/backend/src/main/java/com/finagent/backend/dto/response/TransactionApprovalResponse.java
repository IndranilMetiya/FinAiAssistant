package com.finagent.backend.dto.response;

import com.finagent.backend.entity.enums.PendingTransactionStatus;

import java.time.Instant;

public record TransactionApprovalResponse(

        Long pendingTransactionId,

        Long approvedTransactionId,

        Long version,

        PendingTransactionStatus status,

        Instant reviewedAt,

        boolean synthetic

) {}