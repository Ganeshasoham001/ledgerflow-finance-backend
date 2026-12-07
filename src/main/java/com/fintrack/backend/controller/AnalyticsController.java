package com.fintrack.backend.controller;

import com.fintrack.backend.service.FinanceAnalyticsService;
import com.fintrack.backend.service.FinanceSeedService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

@RestController
@RequestMapping("/api/analytics")
@CrossOrigin(origins = "*")
public class AnalyticsController {

    @Autowired private FinanceAnalyticsService analyticsService;
    @Autowired private FinanceSeedService seedService;

    @GetMapping("/daily")
    public Map<String, Object> getDaily(
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(required = false) String date) {
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        LocalDate d = (date != null && !date.isBlank()) ? LocalDate.parse(date.trim()) : LocalDate.now(ZoneId.of("Asia/Kolkata"));
        return analyticsService.getDailyAnalytics(owner, d);
    }

    @GetMapping("/monthly")
    public Map<String, Object> getMonthly(
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month) {
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        LocalDate now = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        int y = year != null ? year : now.getYear();
        int m = month != null ? month : now.getMonthValue();
        return analyticsService.getMonthlyAnalytics(owner, y, m);
    }

    @GetMapping("/yearly")
    public Map<String, Object> getYearly(
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(required = false) Integer year) {
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        int y = year != null ? year : LocalDate.now(ZoneId.of("Asia/Kolkata")).getYear();
        return analyticsService.getYearlyAnalytics(owner, y);
    }
}
