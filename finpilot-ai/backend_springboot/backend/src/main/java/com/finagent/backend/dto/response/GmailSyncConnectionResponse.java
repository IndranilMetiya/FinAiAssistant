package com.finagent.backend.dto.response;

import java.time.OffsetDateTime;

public record GmailSyncConnectionResponse(

        boolean syncEnabled,

        OffsetDateTime enabledAt,

        OffsetDateTime lastSyncAt

) {}
