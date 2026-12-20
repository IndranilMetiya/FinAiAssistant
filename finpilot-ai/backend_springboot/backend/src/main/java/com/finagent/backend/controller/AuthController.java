package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.UserInfo;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;


@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    @GetMapping("/me")
    public ApiResponse<UserInfo> me(
            @AuthenticationPrincipal OidcUser user) {

        UserInfo info = UserInfo.builder()
                .name(user.getFullName())
                .email(user.getEmail())
                .picture(user.getPicture())
                .build();

        return ApiResponse.<UserInfo>builder()
                .success(true)
                .message("Login Successful")
                .data(info)
                .build();

    }
}