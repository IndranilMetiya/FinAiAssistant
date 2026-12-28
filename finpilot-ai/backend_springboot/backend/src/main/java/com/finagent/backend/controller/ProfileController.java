package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.security.CurrentAccount;
import com.finagent.backend.service.ProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/profile")
@RequiredArgsConstructor
public class ProfileController {
    private final ProfileService profiles;
    private final CurrentAccount account;

    @GetMapping
    public ResponseEntity<ApiResponse<ProfileService.View>> view(@AuthenticationPrincipal OidcUser user) {
        return ok("Profile", account.ownerKey(user));
    }

    @PutMapping
    public ResponseEntity<ApiResponse<ProfileService.View>> update(@AuthenticationPrincipal OidcUser user,
                                                                   @RequestBody ProfileService.Update body) {
        String owner = account.ownerKey(user);
        profiles.update(owner, body);
        return ok("Profile saved", owner);
    }

    @DeleteMapping("/passwords/{id}")
    public ResponseEntity<ApiResponse<ProfileService.View>> forget(@AuthenticationPrincipal OidcUser user, @PathVariable long id) {
        String owner = account.ownerKey(user);
        profiles.forget(owner, id);
        return ok("Password deleted", owner);
    }

    private ResponseEntity<ApiResponse<ProfileService.View>> ok(String message, String owner) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.<ProfileService.View>builder()
                .success(true).message(message).data(profiles.view(owner)).build());
    }
}
