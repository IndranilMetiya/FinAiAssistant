package com.finagent.backend.dto.response;

public record PendingTransactionRecoveryResponse(

        String status,

        int scanned,

        int updated,

        int unchanged,

        int conflicts,

        int unsupported,

        int failed,

        int timingUpdated,

        int merchantsUpdated,

        int categoriesUpdated,

        Long nextAfterId

) {}