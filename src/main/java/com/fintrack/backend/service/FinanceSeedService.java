package com.fintrack.backend.service;

import com.fintrack.backend.model.*;
import com.fintrack.backend.repository.*;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Service
public class FinanceSeedService {

    @Autowired private FinanceCategoryRepository categoryRepo;
    @Autowired private FinanceMonthlyBudgetRepository monthlyBudgetRepo;
    @Autowired private FinanceTransactionRepository txRepo;
    @Autowired private FinanceRecurringRuleRepository recurringRepo;
    @Autowired private FinanceGoalRepository goalRepo;
    @Autowired private FinanceUserSettingsRepository settingsRepo;

    @PostConstruct
    @Transactional
    public void initSohamDefaults() {
        ensureUserInitialized("Soham", true);
    }

    @Transactional
    public void ensureUserInitialized(String ownerUsername, boolean importExcelIfFresh) {
        String owner = (ownerUsername == null || ownerUsername.isBlank()) ? "Soham" : ownerUsername.trim();
        if ("ALL".equalsIgnoreCase(owner)) return;

        FinanceUserSettings settings = settingsRepo.findByOwnerUsernameIgnoreCase(owner).orElseGet(() -> {
            FinanceUserSettings s = new FinanceUserSettings();
            s.setOwnerUsername(owner);
            s.setMonthlyBudgetCap(new BigDecimal("23000.00"));
            s.setMonthlyIncomeTarget(new BigDecimal("50000.00"));
            return settingsRepo.save(s);
        });

        List<FinanceCategory> existingCats = categoryRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc(owner);
        if (existingCats.isEmpty()) {
            seedDefaultCategories(owner);
            existingCats = categoryRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc(owner);
        }

        if (importExcelIfFresh && !settings.isExcelSeeded() && "Soham".equalsIgnoreCase(owner)) {
            if (txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc(owner).isEmpty()) {
                seedNovemberBudgetData(owner, existingCats);
            }
            settings.setExcelSeeded(true);
            settingsRepo.save(settings);
        }
    }

    private void seedDefaultCategories(String owner) {
        record CatSeed(String name, String type, String icon, String color, String budget, int order) {}
        List<CatSeed> seeds = List.of(
            new CatSeed("Home", "EXPENSE", "🏠", "#1E3A5F", "7800.00", 1),
            new CatSeed("Food", "EXPENSE", "🍽️", "#D97706", "4000.00", 2),
            new CatSeed("Other", "EXPENSE", "📦", "#64748B", "3000.00", 3),
            new CatSeed("Flat", "EXPENSE", "🏢", "#0F766E", "2500.00", 4),
            new CatSeed("Personal Items", "EXPENSE", "🛍️", "#BE185D", "2000.00", 5),
            new CatSeed("Auto", "EXPENSE", "🚕", "#2563EB", "1000.00", 6),
            new CatSeed("Entertainment", "EXPENSE", "🎬", "#7C3AED", "1000.00", 7),
            new CatSeed("Travel", "EXPENSE", "🚌", "#0891B2", "700.00", 8),
            new CatSeed("Medical", "EXPENSE", "🏥", "#DC2626", "500.00", 9),
            new CatSeed("Utilities", "EXPENSE", "⚡", "#EA580C", "500.00", 10),
            new CatSeed("Salary", "INCOME", "💰", "#059669", "0.00", 11),
            new CatSeed("Freelance & Bonus", "INCOME", "✨", "#10B981", "0.00", 12),
            new CatSeed("Savings & Investments", "SAVINGS", "🏦", "#0284C7", "0.00", 13)
        );
        for (CatSeed cs : seeds) {
            FinanceCategory c = new FinanceCategory();
            c.setOwnerUsername(owner);
            c.setName(cs.name());
            c.setType(cs.type());
            c.setIcon(cs.icon());
            c.setColor(cs.color());
            c.setDefaultBudget(new BigDecimal(cs.budget()));
            c.setSortOrder(cs.order());
            c.setActive(true);
            categoryRepo.save(c);
        }
    }

    private void seedNovemberBudgetData(String owner, List<FinanceCategory> categories) {
        Map<String, FinanceCategory> catMap = new HashMap<>();
        for (FinanceCategory c : categories) {
            catMap.put(c.getName().toLowerCase(), c);
        }

        // Save explicit November 2026 budget baselines matching November Budget.xlsx (Total ₹23,000)
        for (FinanceCategory c : categories) {
            if ("EXPENSE".equals(c.getType()) && c.getDefaultBudget().compareTo(BigDecimal.ZERO) > 0) {
                FinanceMonthlyBudget mb = new FinanceMonthlyBudget();
                mb.setOwnerUsername(owner);
                mb.setCategoryId(c.getId());
                mb.setBudgetYear(2026);
                mb.setBudgetMonth(11);
                mb.setBudgetAmount(c.getDefaultBudget());
                mb.setNotes("Imported from November Budget.xlsx");
                monthlyBudgetRepo.save(mb);
            }
        }

        // Exact 63 transactions from November Budget.xlsx (2026-11-01 to 2026-11-29, Sum = ₹23,302)
        Object[][] rows = {
            {"2026-11-01", "Liquid premium", "Other", "3299"},
            {"2026-11-01", "Expense", "Other", "161"},
            {"2026-11-02", "Bus from home", "Travel", "100"},
            {"2026-11-02", "Travel expense", "Auto", "38"},
            {"2026-11-02", "Lunch", "Food", "130"},
            {"2026-11-02", "Expense", "Other", "70"},
            {"2026-11-03", "House rent", "Home", "7343"},
            {"2026-11-03", "Bus for Office", "Auto", "30"},
            {"2026-11-03", "Snacks and other", "Food", "184"},
            {"2026-11-03", "Gym membership", "Utilities", "2749"},
            {"2026-11-03", "Grocery", "Flat", "156"},
            {"2026-11-04", "Bus for Office", "Auto", "30"},
            {"2026-11-04", "Snacks and other", "Food", "10"},
            {"2026-11-04", "Grocery", "Flat", "40"},
            {"2026-11-05", "Bus for Office", "Auto", "20"},
            {"2026-11-05", "Chicken and grocery", "Flat", "300"},
            {"2026-11-06", "Bus for Office", "Auto", "125"},
            {"2026-11-06", "Burger King", "Food", "1100"},
            {"2026-11-07", "Auto and bus for movie", "Auto", "100"},
            {"2026-11-07", "Diwali Pradeep and all", "Personal Items", "200"},
            {"2026-11-07", "Snacks", "Food", "180"},
            {"2026-11-08", "Travel expense", "Auto", "260"},
            {"2026-11-08", "Kc das", "Food", "180"},
            {"2026-11-09", "Bus for Office", "Auto", "20"},
            {"2026-11-09", "Grocery", "Flat", "420"},
            {"2026-11-09", "Personal Items", "Personal Items", "100"},
            {"2026-11-10", "Bus for Office", "Auto", "40"},
            {"2026-11-10", "Snacks and other", "Food", "327"},
            {"2026-11-10", "Gifiting", "Other", "622"},
            {"2026-11-10", "Personal Items", "Personal Items", "907"},
            {"2026-11-10", "Atta", "Flat", "54"},
            {"2026-11-11", "Pisir bari uber", "Auto", "167"},
            {"2026-11-12", "Uber to flat", "Auto", "160"},
            {"2026-11-12", "Bus for Office", "Auto", "20"},
            {"2026-11-13", "Bus for Office", "Auto", "20"},
            {"2026-11-13", "Kesar and cheese", "Other", "190"},
            {"2026-11-15", "Book buy", "Personal Items", "320"},
            {"2026-11-16", "Bus from home", "Travel", "100"},
            {"2026-11-16", "Bus for Office", "Auto", "38"},
            {"2026-11-16", "Lunch", "Food", "326"},
            {"2026-11-17", "Bus for Office", "Auto", "30"},
            {"2026-11-17", "Snacks", "Food", "40"},
            {"2026-11-17", "Grocery", "Flat", "330"},
            {"2026-11-18", "Bus for Office", "Auto", "20"},
            {"2026-11-18", "Snacks and other", "Food", "85"},
            {"2026-11-19", "Bus from home", "Travel", "100"},
            {"2026-11-19", "Other travelling charges", "Auto", "30"},
            {"2026-11-21", "Expense in marriage of Didi", "Other", "100"},
            {"2026-11-25", "Bus from home", "Travel", "100"},
            {"2026-11-25", "Auto", "Auto", "28"},
            {"2026-11-25", "Lunch", "Food", "135"},
            {"2026-11-25", "Snacks and other", "Food", "57"},
            {"2026-11-26", "Bus for Office", "Auto", "20"},
            {"2026-11-26", "Snacks and other", "Food", "216"},
            {"2026-11-26", "Vegetables", "Flat", "110"},
            {"2026-11-27", "Bus for Office", "Auto", "30"},
            {"2026-11-27", "Snacks and other", "Food", "126"},
            {"2026-11-27", "Arrowroot", "Flat", "25"},
            {"2026-11-28", "Movie ticket of Sadhyak Bamakhyapa", "Entertainment", "200"},
            {"2026-11-28", "Snacks and other", "Food", "280"},
            {"2026-11-28", "Travel expense", "Auto", "100"},
            {"2026-11-28", "Gifiting", "Other", "70"},
            {"2026-11-29", "Snacks and other", "Food", "434"}
        };

        List<FinanceTransaction> batch = new ArrayList<>();
        for (Object[] r : rows) {
            String catName = (String) r[2];
            FinanceCategory cat = catMap.get(catName.toLowerCase());
            FinanceTransaction tx = new FinanceTransaction();
            tx.setOwnerUsername(owner);
            tx.setTxDate(LocalDate.parse((String) r[0]));
            tx.setDescription((String) r[1]);
            tx.setCategoryId(cat != null ? cat.getId() : null);
            tx.setCategoryName(cat != null ? cat.getName() : catName);
            tx.setType("EXPENSE");
            tx.setAmount(new BigDecimal((String) r[3]));
            tx.setPaymentMethod("Bus for Office".equals(r[1]) || "Auto".equals(r[1]) ? "CASH" : "UPI");
            tx.setSource("EXCEL_IMPORT");
            tx.setRecurring("House rent".equals(r[1]) || "Gym membership".equals(r[1]));
            batch.add(tx);
        }
        txRepo.saveAll(batch);

        if (recurringRepo.findByOwnerUsernameOrderByDayOfMonthAscIdAsc(owner).isEmpty()) {
            seedRecurringRule(owner, "House rent", catMap.get("home"), "7343.00", 3, "BANK_TRANSFER", "2026-11");
            seedRecurringRule(owner, "Gym membership", catMap.get("utilities"), "2749.00", 3, "UPI", "2026-11");
            seedRecurringRule(owner, "Liquid premium", catMap.get("other"), "3299.00", 1, "UPI", "2026-11");
        }

        if (goalRepo.findByOwnerUsernameOrderByCompletedAscTargetDateAscIdDesc(owner).isEmpty()) {
            FinanceGoal g1 = new FinanceGoal();
            g1.setOwnerUsername(owner);
            g1.setTitle("Emergency Cushion");
            g1.setEmoji("🛡️");
            g1.setColor("#0F766E");
            g1.setTargetAmount(new BigDecimal("100000.00"));
            g1.setSavedAmount(new BigDecimal("35000.00"));
            g1.setTargetDate(LocalDate.of(2027, 6, 30));
            g1.setNotes("6-month essential expenses safety buffer");
            goalRepo.save(g1);

            FinanceGoal g2 = new FinanceGoal();
            g2.setOwnerUsername(owner);
            g2.setTitle("Annual Vacation Fund");
            g2.setEmoji("✈️");
            g2.setColor("#D97706");
            g2.setTargetAmount(new BigDecimal("40000.00"));
            g2.setSavedAmount(new BigDecimal("14000.00"));
            g2.setTargetDate(LocalDate.of(2027, 3, 15));
            g2.setNotes("Travel + stay reserve");
            goalRepo.save(g2);
        }
    }

    private void seedRecurringRule(String owner, String desc, FinanceCategory cat, String amt, int day, String pay, String lastPosted) {
        FinanceRecurringRule rule = new FinanceRecurringRule();
        rule.setOwnerUsername(owner);
        rule.setDescription(desc);
        if (cat != null) {
            rule.setCategoryId(cat.getId());
            rule.setCategoryName(cat.getName());
        } else {
            rule.setCategoryName("Other");
        }
        rule.setType("EXPENSE");
        rule.setAmount(new BigDecimal(amt));
        rule.setDayOfMonth(day);
        rule.setPaymentMethod(pay);
        rule.setLastPostedMonth(lastPosted);
        recurringRepo.save(rule);
    }
}
