package com.finagent.backend.dto.response;

import java.time.Instant;

public record PlatformAccessPolicyResponse(

        String accessMode,

        Long updatedBy,

        Instant updatedAt

) {}