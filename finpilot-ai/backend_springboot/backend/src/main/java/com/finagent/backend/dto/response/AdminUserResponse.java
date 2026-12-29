package com.finagent.backend.dto.response;

import java.time.Instant;

public record AdminUserResponse(

        Long id,

        String name,

        String email,

        String role,

        Instant createdAt,

        Instant lastSeenAt,

        boolean gmailAccess,

        boolean gmailConnected

) {}