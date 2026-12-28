package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.repository.AppUserRepository;
import com.finagent.backend.service.HistoricalTransactionService;
import com.finagent.backend.service.InvestmentDetailService;
import com.finagent.backend.service.ManualExpenseService;
import com.finagent.backend.service.MerchantLearningService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

//@Profile("local")
@RestController
@RequestMapping("/api/v1/intelligence")
@RequiredArgsConstructor
public class Phase3Controller {
    private final HistoricalTransactionService history;
    private final InvestmentDetailService investments;
    private final ManualExpenseService manual;
    private final AppUserRepository users;
    private final MerchantLearningService learning;
    private final JdbcTemplate jdbc;

    @PostMapping("/manual-expense")
    public ResponseEntity<ApiResponse<ManualExpenseService.Result>> add(
            @AuthenticationPrincipal OidcUser principal,@RequestBody ManualExpenseService.Request request) {
        return ok(manual.add(owner(principal),request));
    }
    @PostMapping("/history/analyze")
    public ResponseEntity<ApiResponse<HistoricalTransactionService.Page>> analyze(
            @AuthenticationPrincipal OidcUser principal,
            @RegisteredOAuth2AuthorizedClient("google") OAuth2AuthorizedClient client,
            @RequestParam(defaultValue="0") long afterId,@RequestParam(defaultValue="5") int limit) {
        return ok(history.analyze(owner(principal),token(principal,client),afterId,limit));
    }
    public record ApplyRequest(Long version) {}
    @PostMapping("/history/{id}/apply")
    public ResponseEntity<ApiResponse<Boolean>> apply(@AuthenticationPrincipal OidcUser principal,
                                                      @PathVariable long id,@RequestBody ApplyRequest request) {
        return ok(history.apply(owner(principal),id,request.version()));
    }
    public record Preference(String merchant,String category) {}
    @GetMapping("/learning")
    public ResponseEntity<ApiResponse<List<Preference>>> preferences(@AuthenticationPrincipal OidcUser principal) {
        String key=owner(principal);
        return ok(jdbc.query("""
                SELECT merchant_key,category FROM merchant_category_preferences
                WHERE owner_key=? ORDER BY updated_at DESC LIMIT 100
                """,(rs,n)->new Preference(rs.getString(1),rs.getString(2)),key));
    }
    @GetMapping("/learning/test")
    public ResponseEntity<ApiResponse<String>> testLearning(@AuthenticationPrincipal OidcUser principal,
                                                            @RequestParam String merchant) {
        if(merchant.isBlank()||merchant.length()>255)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid merchant name");
        return ok(learning.apply(owner(principal),merchant,"UNCATEGORIZED"));
    }
    @PostMapping("/investments/analyze")
    public ResponseEntity<ApiResponse<InvestmentDetailService.ScanPage>> analyzeInvestments(
            @AuthenticationPrincipal OidcUser principal,
            @RegisteredOAuth2AuthorizedClient("google") OAuth2AuthorizedClient client,
            @RequestParam(defaultValue="0") long afterId,@RequestParam(defaultValue="3") int limit) {
        return ok(investments.analyze(owner(principal),token(principal,client),afterId,limit));
    }
    @GetMapping("/investments")
    public ResponseEntity<ApiResponse<List<InvestmentDetailService.Detail>>> list(
            @AuthenticationPrincipal OidcUser principal,@RequestParam String month) {
        return ok(investments.list(owner(principal),month));
    }
    @GetMapping("/investments/{id}/matches")
    public ResponseEntity<ApiResponse<List<InvestmentDetailService.Match>>> candidates(
            @AuthenticationPrincipal OidcUser principal,@PathVariable long id) {
        return ok(investments.candidates(owner(principal),id));
    }
    public record MatchRequest(Long transactionId) {}
    @PostMapping("/investments/{id}/match")
    public ResponseEntity<ApiResponse<Boolean>> match(
            @AuthenticationPrincipal OidcUser principal,@PathVariable long id,@RequestBody MatchRequest request) {
        if(request==null||request.transactionId()==null||request.transactionId()<1)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid transaction");
        return ok(investments.reconcile(owner(principal),id,request.transactionId()));
    }

    private String owner(OidcUser principal) {
        if(principal==null||principal.getIdToken().getIssuer()==null||principal.getSubject()==null||principal.getSubject().isBlank())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Google login required");
        String key=principal.getIdToken().getIssuer()+"|"+principal.getSubject();
        users.findByOwnerKey(key).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"User account not found"));
        return key;
    }
    private String token(OidcUser principal,OAuth2AuthorizedClient client) {
        if(principal==null||client==null||!principal.getName().equals(client.getPrincipalName())
                ||!"google".equals(client.getClientRegistration().getRegistrationId())
                ||client.getAccessToken()==null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Reconnect Google");
        return client.getAccessToken().getTokenValue();
    }
    private <T> ResponseEntity<ApiResponse<T>> ok(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.<T>builder().success(true).message("Completed").data(result).build());
    }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> failure(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.<Void>builder().success(false).message(ex.getReason()).build());
    }
}
