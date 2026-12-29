package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.security.AppSignInHandler;
import com.finagent.backend.security.AppTokenFilter;
import com.finagent.backend.service.AppSessionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;

/** Sign-in for the phone apps: Google in the phone's browser, then a one-time code, then a token. */
@RestController
@RequestMapping("/api/v1/app")
@RequiredArgsConstructor
public class AppSessionController {
    private final AppSessionService sessions;

    public record SignIn(String code, String verifier, String device) {
        @Override public String toString() { return "SignIn[REDACTED]"; }
    }
    public record Session(String token) {
        @Override public String toString() { return "Session[REDACTED]"; }
    }

    // Opened by the app in the phone's browser.
    @GetMapping("/sign-in")
    public ResponseEntity<Void> start(@RequestParam String challenge, @RequestParam String state,
                                      @RequestParam(defaultValue = "false") boolean reconnect, HttpServletRequest request) {
        if (!challenge.matches("[0-9a-f]{64}") || !state.matches("[A-Za-z0-9_-]{16,64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid sign-in request");
        }
        AppSignInHandler.start(request, challenge, state);
        return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .location(URI.create("/oauth2/authorization/google?" + (reconnect ? "reconnect=true" : "choose=true"))).build();
    }

    @PostMapping("/session")
    public ResponseEntity<ApiResponse<Session>> finish(@RequestBody SignIn body) {
        return ok("Signed in", new Session(sessions.exchange(body.code(), body.verifier(), body.device())));
    }

    @DeleteMapping("/session")
    public ResponseEntity<ApiResponse<Boolean>> signOut(HttpServletRequest request) {
        String token = AppTokenFilter.token(request);
        if (token == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not signed in from the app");
        sessions.signOut(token);
        return ok("Signed out", true);
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message(message).data(data).build());
    }
}
