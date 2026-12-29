package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.UserInfo;
import com.finagent.backend.entity.AppUser;
import com.finagent.backend.service.AppUserService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AppUserService appUserService;

    @GetMapping("/me")
    public ApiResponse<UserInfo> me(
            @AuthenticationPrincipal OidcUser user) {

        AppUser appUser =
                appUserService.registerOrUpdateUser(user);

        UserInfo info = UserInfo.builder()
                .id(appUser.getId())
                .name(appUser.getName())
                .email(appUser.getEmail())
                .picture(appUser.getPicture())
                .role(appUser.getRole().name())
                .gmailAccess(appUser.hasGmailAccess())
                .build();

        return ApiResponse.<UserInfo>builder()
                .success(true)
                .message("Login Successful")
                .data(info)
                .build();
    }
}