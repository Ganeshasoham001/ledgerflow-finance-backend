package com.fintrack.backend.controller;

import com.fintrack.backend.security.AuthTokenService;
import com.fintrack.backend.service.FinanceAnalyticsService;
import com.fintrack.backend.service.FinanceSeedService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

@RestController
@RequestMapping("/api/analytics")
@CrossOrigin(origins = "*", allowedHeaders = "*")
public class AnalyticsController {

    @Autowired private FinanceAnalyticsService analyticsService;
    @Autowired private FinanceSeedService seedService;
    @Autowired private AuthTokenService authTokenService;

    @GetMapping("/daily")
    public Map<String, Object> getDaily(
            HttpServletRequest request,
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(required = false) String date) {
        authTokenService.requireUser(request);
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        LocalDate d = (date != null && !date.isBlank()) ? LocalDate.parse(date.trim()) : LocalDate.now(ZoneId.of("Asia/Kolkata"));
        return analyticsService.getDailyAnalytics(owner, d);
    }

    @GetMapping("/monthly")
    public Map<String, Object> getMonthly(
            HttpServletRequest request,
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month) {
        authTokenService.requireUser(request);
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        LocalDate now = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        int y = year != null ? year : now.getYear();
        int m = month != null ? month : now.getMonthValue();
        return analyticsService.getMonthlyAnalytics(owner, y, m);
    }

    @GetMapping("/yearly")
    public Map<String, Object> getYearly(
            HttpServletRequest request,
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(required = false) Integer year) {
        authTokenService.requireUser(request);
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        int y = year != null ? year : LocalDate.now(ZoneId.of("Asia/Kolkata")).getYear();
        return analyticsService.getYearlyAnalytics(owner, y);
    }
}
