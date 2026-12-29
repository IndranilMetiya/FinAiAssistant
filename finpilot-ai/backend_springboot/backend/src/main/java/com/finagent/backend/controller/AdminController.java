package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.AdminUserResponse;
import com.finagent.backend.repository.AppUserRepository;
import com.finagent.backend.service.GmailConnectionService;

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminController {

    private final AppUserRepository appUserRepository;

    private final GmailConnectionService gmailConnectionService;

    @GetMapping("/users")
    public ApiResponse<Page<AdminUserResponse>> getUsers(

            @RequestParam(defaultValue = "0") int page,

            @RequestParam(defaultValue = "20") int size) {

        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid pagination parameters"
            );
        }

        var connected = gmailConnectionService.connectedUsers();

        Page<AdminUserResponse> response =
                appUserRepository.findAll(
                        PageRequest.of(
                                page,
                                size,
                                Sort.by("id").ascending()
                        )
                ).map(user -> new AdminUserResponse(
                        user.getId(),
                        user.getName(),
                        user.getEmail(),
                        user.getRole().name(),
                        user.getCreatedAt(),
                        user.getLastSeenAt(),
                        user.hasGmailAccess(),
                        connected.contains(user.getId())
                ));

        return ApiResponse
                .<Page<AdminUserResponse>>builder()
                .success(true)
                .message("Users retrieved successfully")
                .data(response)
                .build();
    }

    /** Lets a user connect Gmail, or takes it away and disconnects them. Their transactions are kept. */
    @PostMapping("/gmail-access")
    public ApiResponse<Boolean> setGmailAccess(

            @AuthenticationPrincipal OidcUser admin,

            @RequestParam("userId") Long userId,

            @RequestParam("allowed") boolean allowed) {

        gmailConnectionService.setAccess(admin, userId, allowed);

        return ApiResponse
                .<Boolean>builder()
                .success(true)
                .message(allowed ? "Gmail access allowed" : "Gmail access removed")
                .data(allowed)
                .build();
    }
}
