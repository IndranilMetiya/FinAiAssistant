package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.FeatureAccessResponse;
import com.finagent.backend.service.FeatureGrantService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class FeatureGrantController {

    private final FeatureGrantService featureGrantService;


    @PostMapping("/api/v1/admin/feature-grants")
    public ApiResponse<FeatureAccessResponse> grantAccess(

            @AuthenticationPrincipal OidcUser user,

            @RequestParam("userId") Long userId,

            @RequestParam("grantType")
            FeatureGrantService.GrantType grantType,

            @RequestParam("durationDays")
            int durationDays) {

        return ApiResponse
                .<FeatureAccessResponse>builder()
                .success(true)
                .message("Feature access granted successfully")
                .data(featureGrantService.grantAccess(
                        user,
                        userId,
                        grantType,
                        durationDays
                ))
                .build();
    }


    @PostMapping("/api/v1/admin/feature-grants/revoke")
    public ApiResponse<FeatureAccessResponse> revokeAccess(

            @AuthenticationPrincipal OidcUser user,

            @RequestParam("userId") Long userId) {

        return ApiResponse
                .<FeatureAccessResponse>builder()
                .success(true)
                .message("Complimentary access revoked")
                .data(featureGrantService.revokeAccess(
                        user,
                        userId
                ))
                .build();
    }


    @GetMapping("/api/v1/auth/access")
    public ApiResponse<FeatureAccessResponse> getMyAccess(

            @AuthenticationPrincipal OidcUser user) {

        return ApiResponse
                .<FeatureAccessResponse>builder()
                .success(true)
                .message("User access retrieved successfully")
                .data(featureGrantService.getMyAccess(user))
                .build();
    }
}