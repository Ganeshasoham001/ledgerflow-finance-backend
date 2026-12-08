package com.fintrack.backend.controller;

import com.fintrack.backend.model.*;
import com.fintrack.backend.repository.*;
import com.fintrack.backend.security.AuthTokenService;
import com.fintrack.backend.service.FinanceSeedService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "*", allowedHeaders = "*")
public class PlanningController {

    @Autowired private FinanceRecurringRuleRepository recurringRepo;
    @Autowired private FinanceGoalRepository goalRepo;
    @Autowired private FinanceUserSettingsRepository settingsRepo;
    @Autowired private FinanceCategoryRepository categoryRepo;
    @Autowired private FinanceTransactionRepository txRepo;
    @Autowired private FinanceSeedService seedService;
    @Autowired private AuthTokenService authTokenService;

    // --- Recurring Bills & Rules ---
    @GetMapping("/recurring")
    public List<FinanceRecurringRule> listRecurring(HttpServletRequest request, @RequestParam(defaultValue = "Soham") String owner) {
        authTokenService.requireUser(request);
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        return "ALL".equalsIgnoreCase(owner.trim())
            ? recurringRepo.findAllByOrderByDayOfMonthAscIdAsc()
            : recurringRepo.findByOwnerUsernameOrderByDayOfMonthAscIdAsc(owner.trim());
    }

    @PostMapping("/recurring")
    public ResponseEntity<?> createRecurring(HttpServletRequest request, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        String owner = actor.name();

        FinanceRecurringRule rule = new FinanceRecurringRule();
        rule.setOwnerUsername(owner);
        rule.setDescription(payload.get("description").toString().trim());
        rule.setAmount(new BigDecimal(payload.get("amount").toString().trim()));
        rule.setType(payload.getOrDefault("type", "EXPENSE").toString().trim().toUpperCase());
        rule.setPaymentMethod(payload.getOrDefault("paymentMethod", "UPI").toString().trim().toUpperCase());
        rule.setDayOfMonth(Integer.parseInt(payload.getOrDefault("dayOfMonth", 1).toString()));
        rule.setActive(true);

        if (payload.get("categoryId") != null) {
            Long catId = Long.valueOf(payload.get("categoryId").toString());
            categoryRepo.findById(catId).ifPresent(c -> {
                authTokenService.assertOwner(actor, c.getOwnerUsername());
                rule.setCategoryId(c.getId());
                rule.setCategoryName(c.getName());
            });
        }
        if (rule.getCategoryName() == null) {
            rule.setCategoryName(payload.getOrDefault("categoryName", "Other").toString());
        }
        return ResponseEntity.ok(recurringRepo.save(rule));
    }

    @DeleteMapping("/recurring/{id}")
    public ResponseEntity<?> deleteRecurring(HttpServletRequest request, @PathVariable Long id) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        FinanceRecurringRule rule = recurringRepo.findById(id).orElse(null);
        if (rule == null) return ResponseEntity.notFound().build();
        authTokenService.assertOwner(actor, rule.getOwnerUsername());

        recurringRepo.deleteById(id);
        return ResponseEntity.ok(Map.of("message", "Recurring rule deleted"));
    }

    @PostMapping("/recurring/{id}/post")
    @Transactional
    public ResponseEntity<?> postRecurringForMonth(HttpServletRequest request, @PathVariable Long id, @RequestParam int year, @RequestParam int month) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        FinanceRecurringRule rule = recurringRepo.findById(id).orElse(null);
        if (rule == null) return ResponseEntity.notFound().build();
        authTokenService.assertOwner(actor, rule.getOwnerUsername());

        YearMonth ym = YearMonth.of(year, month);
        int safeDay = Math.min(rule.getDayOfMonth() != null ? rule.getDayOfMonth() : 1, ym.lengthOfMonth());
        LocalDate txDate = ym.atDay(safeDay);

        FinanceTransaction tx = new FinanceTransaction();
        tx.setOwnerUsername(actor.name());
        tx.setTxDate(txDate);
        tx.setDescription(rule.getDescription());
        tx.setCategoryId(rule.getCategoryId());
        tx.setCategoryName(rule.getCategoryName());
        tx.setType(rule.getType());
        tx.setAmount(rule.getAmount());
        tx.setPaymentMethod(rule.getPaymentMethod());
        tx.setRecurring(true);
        tx.setRecurringRuleId(rule.getId());
        tx.setSource("RECURRING");
        txRepo.save(tx);

        rule.setLastPostedMonth(ym.toString());
        recurringRepo.save(rule);
        return ResponseEntity.ok(tx);
    }

    // --- Savings Goals ---
    @GetMapping("/goals")
    public List<FinanceGoal> listGoals(HttpServletRequest request, @RequestParam(defaultValue = "Soham") String owner) {
        authTokenService.requireUser(request);
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        return "ALL".equalsIgnoreCase(owner.trim())
            ? goalRepo.findAllByOrderByCompletedAscTargetDateAscIdDesc()
            : goalRepo.findByOwnerUsernameOrderByCompletedAscTargetDateAscIdDesc(owner.trim());
    }

    @PostMapping("/goals")
    public ResponseEntity<?> createGoal(HttpServletRequest request, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        FinanceGoal g = new FinanceGoal();
        g.setOwnerUsername(actor.name());
        g.setTitle(payload.get("title").toString().trim());
        g.setEmoji(payload.getOrDefault("emoji", "🎯").toString());
        g.setColor(payload.getOrDefault("color", "#0F766E").toString());
        g.setTargetAmount(new BigDecimal(payload.get("targetAmount").toString().trim()));
        g.setSavedAmount(payload.get("savedAmount") != null ? new BigDecimal(payload.get("savedAmount").toString().trim()) : BigDecimal.ZERO);
        if (payload.get("targetDate") != null && !payload.get("targetDate").toString().isBlank()) {
            g.setTargetDate(LocalDate.parse(payload.get("targetDate").toString().trim()));
        }
        g.setNotes(payload.get("notes") != null ? payload.get("notes").toString().trim() : null);
        g.setCompleted(g.getSavedAmount().compareTo(g.getTargetAmount()) >= 0);
        return ResponseEntity.ok(goalRepo.save(g));
    }

    @PostMapping("/goals/{id}/contribute")
    @Transactional
    public ResponseEntity<?> contributeToGoal(HttpServletRequest request, @PathVariable Long id, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        FinanceGoal g = goalRepo.findById(id).orElse(null);
        if (g == null) return ResponseEntity.notFound().build();
        authTokenService.assertOwner(actor, g.getOwnerUsername());

        BigDecimal add = new BigDecimal(payload.get("amount").toString().trim());
        g.setSavedAmount(g.getSavedAmount().add(add));
        if (g.getSavedAmount().compareTo(g.getTargetAmount()) >= 0) {
            g.setCompleted(true);
        }
        goalRepo.save(g);

        if (Boolean.TRUE.equals(payload.get("recordTransaction"))) {
            FinanceCategory savCat = categoryRepo.findByOwnerUsernameAndNameIgnoreCase(g.getOwnerUsername(), "Savings & Investments").orElse(null);
            FinanceTransaction tx = new FinanceTransaction();
            tx.setOwnerUsername(actor.name());
            tx.setTxDate(payload.get("date") != null ? LocalDate.parse(payload.get("date").toString()) : LocalDate.now());
            tx.setDescription("Goal contribution: " + g.getTitle());
            tx.setCategoryId(savCat != null ? savCat.getId() : null);
            tx.setCategoryName(savCat != null ? savCat.getName() : "Savings & Investments");
            tx.setType("SAVINGS");
            tx.setAmount(add);
            tx.setPaymentMethod("BANK_TRANSFER");
            tx.setSource("MANUAL");
            txRepo.save(tx);
        }

        return ResponseEntity.ok(g);
    }

    @DeleteMapping("/goals/{id}")
    public ResponseEntity<?> deleteGoal(HttpServletRequest request, @PathVariable Long id) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        FinanceGoal g = goalRepo.findById(id).orElse(null);
        if (g == null) return ResponseEntity.notFound().build();
        authTokenService.assertOwner(actor, g.getOwnerUsername());

        goalRepo.deleteById(id);
        return ResponseEntity.ok(Map.of("message", "Goal deleted"));
    }

    // --- Settings ---
    @GetMapping("/settings")
    public FinanceUserSettings getSettings(HttpServletRequest request, @RequestParam(defaultValue = "Soham") String owner) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        String target = "ALL".equalsIgnoreCase(owner.trim()) ? actor.name() : owner.trim();
        seedService.ensureUserInitialized(target, "Soham".equalsIgnoreCase(target));
        return settingsRepo.findByOwnerUsernameIgnoreCase(target).orElseThrow();
    }

    @PutMapping("/settings")
    public FinanceUserSettings updateSettings(HttpServletRequest request, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        String target = actor.name();
        FinanceUserSettings s = settingsRepo.findByOwnerUsernameIgnoreCase(target).orElseGet(FinanceUserSettings::new);
        s.setOwnerUsername(target);
        if (payload.get("currencySymbol") != null) s.setCurrencySymbol(payload.get("currencySymbol").toString());
        if (payload.get("monthlyBudgetCap") != null) s.setMonthlyBudgetCap(new BigDecimal(payload.get("monthlyBudgetCap").toString()));
        if (payload.get("monthlyIncomeTarget") != null) s.setMonthlyIncomeTarget(new BigDecimal(payload.get("monthlyIncomeTarget").toString()));
        if (payload.get("weekStartsOn") != null) s.setWeekStartsOn(payload.get("weekStartsOn").toString());
        s.setUpdatedAt(Instant.now());
        return settingsRepo.save(s);
    }
}
