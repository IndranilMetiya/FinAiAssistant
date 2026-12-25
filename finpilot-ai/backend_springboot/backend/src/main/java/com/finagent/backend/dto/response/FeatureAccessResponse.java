package com.finagent.backend.dto.response;

import java.time.Instant;

public record FeatureAccessResponse(

        Long userId,

        String membership,

        boolean proEnabled,

        boolean tester,

        Instant expiresAt,

        String accessMode

) {}