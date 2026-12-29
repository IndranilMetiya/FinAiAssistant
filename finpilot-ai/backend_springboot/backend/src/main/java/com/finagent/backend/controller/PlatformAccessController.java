package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.PlatformAccessPolicyResponse;
import com.finagent.backend.service.PlatformAccessPolicyService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/platform-access")
@RequiredArgsConstructor
public class PlatformAccessController {

    private final PlatformAccessPolicyService policyService;


    @GetMapping
    public ApiResponse<PlatformAccessPolicyResponse> getPolicy() {

        return ApiResponse
                .<PlatformAccessPolicyResponse>builder()
                .success(true)
                .message("Platform access policy retrieved")
                .data(policyService.getPolicy())
                .build();
    }


    @PostMapping
    public ApiResponse<PlatformAccessPolicyResponse> updatePolicy(

            Authentication authentication,

            @RequestParam("accessMode")
            PlatformAccessPolicyService.AccessMode accessMode) {

        return ApiResponse
                .<PlatformAccessPolicyResponse>builder()
                .success(true)
                .message("Platform access policy updated")
                .data(policyService.updatePolicy(
                        authentication,
                        accessMode
                ))
                .build();
    }
}