package com.finagent.backend.controller;

import com.finagent.backend.common.ApiResponse;
import com.finagent.backend.dto.response.DashboardResponse;
import com.finagent.backend.service.DashboardService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;


    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<DashboardResponse.Summary>>
    getSummary(

            @AuthenticationPrincipal OidcUser principal,

            @RequestParam(required = false) String month) {

        return success(
                dashboardService.getSummary(
                        principal,
                        month
                )
        );
    }


    @GetMapping("/categories")
    public ResponseEntity<ApiResponse<
            List<DashboardResponse.CategoryExpense>>>
    getCategories(

            @AuthenticationPrincipal OidcUser principal,

            @RequestParam(required = false) String month) {

        return success(
                dashboardService.getCategories(
                        principal,
                        month
                )
        );
    }


    @GetMapping("/monthly-trend")
    public ResponseEntity<ApiResponse<
            List<DashboardResponse.MonthlyTrend>>>
    getMonthlyTrend(

            @AuthenticationPrincipal OidcUser principal,

            @RequestParam(required = false) String month,

            @RequestParam(defaultValue = "6") int months) {

        return success(
                dashboardService.getMonthlyTrend(
                        principal,
                        month,
                        months
                )
        );
    }


    @GetMapping("/all-time")
    public ResponseEntity<ApiResponse<DashboardResponse.AllTime>>
    getAllTime(@AuthenticationPrincipal OidcUser principal) {

        return success(dashboardService.getAllTime(principal));
    }


    @GetMapping("/recent-transactions")
    public ResponseEntity<ApiResponse<
            List<DashboardResponse.RecentTransaction>>>
    getRecentTransactions(

            @AuthenticationPrincipal OidcUser principal,

            @RequestParam(required = false) String month,

            @RequestParam(defaultValue = "10") int limit) {

        return success(
                dashboardService.getRecentTransactions(
                        principal,
                        month,
                        limit
                )
        );
    }


    @GetMapping("/sync-status")
    public ResponseEntity<ApiResponse<
            DashboardResponse.SyncStatus>>
    getSyncStatus(

            @AuthenticationPrincipal OidcUser principal) {

        return success(
                dashboardService.getSyncStatus(principal)
        );
    }


    private <T> ResponseEntity<ApiResponse<T>> success(
            T data) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse.<T>builder()
                                .success(true)
                                .message("Dashboard data retrieved")
                                .data(data)
                                .build()
                );
    }
}