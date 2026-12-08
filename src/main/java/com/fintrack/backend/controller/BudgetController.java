package com.fintrack.backend.controller;

import com.fintrack.backend.model.FinanceCategory;
import com.fintrack.backend.model.FinanceMonthlyBudget;
import com.fintrack.backend.repository.FinanceCategoryRepository;
import com.fintrack.backend.repository.FinanceMonthlyBudgetRepository;
import com.fintrack.backend.security.AuthTokenService;
import com.fintrack.backend.service.FinanceAnalyticsService;
import com.fintrack.backend.service.FinanceSeedService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.*;

@RestController
@RequestMapping("/api/budgets")
@CrossOrigin(origins = "*", allowedHeaders = "*")
public class BudgetController {

    @Autowired private FinanceCategoryRepository categoryRepo;
    @Autowired private FinanceMonthlyBudgetRepository monthlyBudgetRepo;
    @Autowired private FinanceAnalyticsService analyticsService;
    @Autowired private FinanceSeedService seedService;
    @Autowired private AuthTokenService authTokenService;

    @GetMapping
    public ResponseEntity<?> getMonthBudgets(
            HttpServletRequest request,
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam int year,
            @RequestParam int month) {
        authTokenService.requireUser(request);
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        return ResponseEntity.ok(analyticsService.getMonthlyAnalytics(owner, year, month));
    }

    @PutMapping("/monthly")
    @Transactional
    public ResponseEntity<?> upsertMonthlyBudget(HttpServletRequest request, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        String owner = actor.name();

        Long categoryId = Long.valueOf(payload.get("categoryId").toString());
        int year = Integer.parseInt(payload.get("year").toString());
        int month = Integer.parseInt(payload.get("month").toString());
        BigDecimal amount = new BigDecimal(payload.get("budgetAmount").toString().trim());
        String notes = payload.get("notes") != null ? payload.get("notes").toString().trim() : null;

        FinanceCategory cat = categoryRepo.findById(categoryId).orElse(null);
        if (cat == null) return ResponseEntity.notFound().build();
        authTokenService.assertOwner(actor, cat.getOwnerUsername());

        FinanceMonthlyBudget mb = monthlyBudgetRepo
            .findByOwnerUsernameAndCategoryIdAndBudgetYearAndBudgetMonth(owner, categoryId, year, month)
            .orElseGet(FinanceMonthlyBudget::new);

        mb.setOwnerUsername(owner);
        mb.setCategoryId(categoryId);
        mb.setBudgetYear(year);
        mb.setBudgetMonth(month);
        mb.setBudgetAmount(amount);
        mb.setNotes(notes);
        mb.setUpdatedAt(Instant.now());

        if (Boolean.TRUE.equals(payload.get("alsoUpdateDefault"))) {
            cat.setDefaultBudget(amount);
            categoryRepo.save(cat);
        }

        return ResponseEntity.ok(monthlyBudgetRepo.save(mb));
    }

    @PutMapping("/monthly/batch")
    @Transactional
    public ResponseEntity<?> batchUpsertMonthlyBudgets(HttpServletRequest request, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        String owner = actor.name();

        int year = Integer.parseInt(payload.get("year").toString());
        int month = Integer.parseInt(payload.get("month").toString());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) payload.get("items");

        if (items == null) return ResponseEntity.badRequest().body(Map.of("message", "Items list required"));

        for (Map<String, Object> item : items) {
            Long catId = Long.valueOf(item.get("categoryId").toString());
            FinanceCategory cat = categoryRepo.findById(catId).orElse(null);
            if (cat == null) continue;
            authTokenService.assertOwner(actor, cat.getOwnerUsername());

            BigDecimal amount = new BigDecimal(item.get("budgetAmount").toString().trim());
            FinanceMonthlyBudget mb = monthlyBudgetRepo
                .findByOwnerUsernameAndCategoryIdAndBudgetYearAndBudgetMonth(owner, catId, year, month)
                .orElseGet(FinanceMonthlyBudget::new);
            mb.setOwnerUsername(owner);
            mb.setCategoryId(catId);
            mb.setBudgetYear(year);
            mb.setBudgetMonth(month);
            mb.setBudgetAmount(amount);
            mb.setUpdatedAt(Instant.now());
            monthlyBudgetRepo.save(mb);
        }
        return ResponseEntity.ok(Map.of("message", "Monthly budgets updated"));
    }

    @PostMapping("/copy-previous")
    @Transactional
    public ResponseEntity<?> copyFromPreviousMonth(HttpServletRequest request, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        String owner = actor.name();

        int year = Integer.parseInt(payload.get("year").toString());
        int month = Integer.parseInt(payload.get("month").toString());

        YearMonth prev = YearMonth.of(year, month).minusMonths(1);
        List<FinanceCategory> cats = categoryRepo.findByOwnerUsernameAndActiveTrueOrderBySortOrderAscNameAsc(owner);
        Map<Long, BigDecimal> prevBudgets = analyticsService.getEffectiveBudgetsForMonth(owner, prev.getYear(), prev.getMonthValue(), cats);

        for (FinanceCategory c : cats) {
            if (!"EXPENSE".equalsIgnoreCase(c.getType())) continue;
            BigDecimal amt = prevBudgets.getOrDefault(c.getId(), c.getDefaultBudget());
            FinanceMonthlyBudget mb = monthlyBudgetRepo
                .findByOwnerUsernameAndCategoryIdAndBudgetYearAndBudgetMonth(owner, c.getId(), year, month)
                .orElseGet(FinanceMonthlyBudget::new);
            mb.setOwnerUsername(owner);
            mb.setCategoryId(c.getId());
            mb.setBudgetYear(year);
            mb.setBudgetMonth(month);
            mb.setBudgetAmount(amt);
            mb.setNotes("Copied from " + prev);
            mb.setUpdatedAt(Instant.now());
            monthlyBudgetRepo.save(mb);
        }
        return ResponseEntity.ok(Map.of("message", "Copied budgets from " + prev));
    }
}
