package com.fintrack.backend.service;

import com.fintrack.backend.model.FinanceCategory;
import com.fintrack.backend.model.FinanceMonthlyBudget;
import com.fintrack.backend.model.FinanceTransaction;
import com.fintrack.backend.repository.FinanceCategoryRepository;
import com.fintrack.backend.repository.FinanceMonthlyBudgetRepository;
import com.fintrack.backend.repository.FinanceTransactionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class FinanceAnalyticsService {

    @Autowired private FinanceTransactionRepository txRepo;
    @Autowired private FinanceCategoryRepository categoryRepo;
    @Autowired private FinanceMonthlyBudgetRepository monthlyBudgetRepo;

    @Autowired
    public FinanceAnalyticsService() {}

    public FinanceAnalyticsService(
            FinanceTransactionRepository txRepo,
            FinanceCategoryRepository categoryRepo,
            FinanceMonthlyBudgetRepository monthlyBudgetRepo) {
        this.txRepo = txRepo;
        this.categoryRepo = categoryRepo;
        this.monthlyBudgetRepo = monthlyBudgetRepo;
    }

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static String normCatName(String name) {
        return (name == null || name.isBlank()) ? "other" : name.trim().toLowerCase(Locale.ROOT);
    }

    private static String normType(String type) {
        return (type == null || type.isBlank()) ? "EXPENSE" : type.trim().toUpperCase(Locale.ROOT);
    }

    private boolean isAllOwners(String owner) {
        return owner == null || owner.isBlank() || "ALL".equalsIgnoreCase(owner.trim());
    }

    private List<FinanceTransaction> getTxBetween(String owner, LocalDate start, LocalDate end) {
        if (isAllOwners(owner)) {
            return txRepo.findByTxDateBetweenOrderByTxDateDescIdDesc(start, end);
        }
        return txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(owner.trim(), start, end);
    }

    private List<FinanceTransaction> getAllTx(String owner) {
        if (isAllOwners(owner)) {
            return txRepo.findAllByOrderByTxDateDescIdDesc();
        }
        return txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc(owner.trim());
    }

    private List<FinanceCategory> getCategories(String owner) {
        if (isAllOwners(owner)) {
            return categoryRepo.findAllByOrderBySortOrderAscNameAsc();
        }
        return categoryRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc(owner.trim());
    }

    public Map<Long, BigDecimal> getEffectiveBudgetsForMonth(String owner, int year, int month, List<FinanceCategory> categories) {
        List<FinanceMonthlyBudget> overrides = isAllOwners(owner)
            ? monthlyBudgetRepo.findByBudgetYearAndBudgetMonth(year, month)
            : monthlyBudgetRepo.findByOwnerUsernameAndBudgetYearAndBudgetMonth(owner.trim(), year, month);

        Map<Long, BigDecimal> overrideMap = new HashMap<>();
        for (FinanceMonthlyBudget mb : overrides) {
            overrideMap.put(mb.getCategoryId(), mb.getBudgetAmount());
        }

        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        for (FinanceCategory c : categories) {
            if (!c.isActive()) continue;
            result.put(c.getId(), overrideMap.getOrDefault(c.getId(), c.getDefaultBudget() != null ? c.getDefaultBudget() : BigDecimal.ZERO));
        }
        return result;
    }

    public Map<String, Object> getDailyAnalytics(String owner, LocalDate targetDate) {
        LocalDate date = targetDate != null ? targetDate : LocalDate.now(IST);
        LocalDate weekStart = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
        LocalDate weekEnd = weekStart.plusDays(6);

        YearMonth ym = YearMonth.from(date);
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.atEndOfMonth();

        List<FinanceTransaction> weekTxs = getTxBetween(owner, weekStart, weekEnd);
        List<FinanceTransaction> monthTxs = getTxBetween(owner, monthStart, monthEnd);
        List<FinanceCategory> categories = getCategories(owner);
        Map<Long, BigDecimal> monthBudgets = getEffectiveBudgetsForMonth(owner, date.getYear(), date.getMonthValue(), categories);

        List<FinanceTransaction> dayTxs = weekTxs.stream()
            .filter(t -> date.equals(t.getTxDate()))
            .toList();

        BigDecimal dayExpense = sumByType(dayTxs, "EXPENSE");
        BigDecimal dayIncome = sumByType(dayTxs, "INCOME");
        BigDecimal dayFood = dayTxs.stream()
            .filter(t -> "EXPENSE".equals(t.getType()) && "Food".equalsIgnoreCase(t.getCategoryName()))
            .map(FinanceTransaction::getAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        Optional<FinanceTransaction> topNonFood = dayTxs.stream()
            .filter(t -> "EXPENSE".equals(t.getType()) && !"Food".equalsIgnoreCase(t.getCategoryName()))
            .max(Comparator.comparing(FinanceTransaction::getAmount));

        BigDecimal weekExpense = sumByType(weekTxs, "EXPENSE");
        BigDecimal monthExpense = sumByType(monthTxs, "EXPENSE");
        BigDecimal monthTotalBudget = categories.stream()
            .filter(c -> c.isActive() && "EXPENSE".equals(c.getType()))
            .map(c -> monthBudgets.getOrDefault(c.getId(), BigDecimal.ZERO))
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal remainingBudget = monthTotalBudget.subtract(monthExpense);
        int daysLeft = Math.max(1, ym.lengthOfMonth() - date.getDayOfMonth() + 1);
        BigDecimal dailySafeAllowance = remainingBudget.compareTo(BigDecimal.ZERO) > 0
            ? remainingBudget.divide(BigDecimal.valueOf(daysLeft), 2, RoundingMode.HALF_UP)
            : BigDecimal.ZERO;

        List<Map<String, Object>> rollingWeek = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate d = weekStart.plusDays(i);
            BigDecimal dExp = weekTxs.stream()
                .filter(t -> d.equals(t.getTxDate()) && "EXPENSE".equals(t.getType()))
                .map(FinanceTransaction::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
            long cnt = weekTxs.stream().filter(t -> d.equals(t.getTxDate())).count();
            Map<String, Object> dayItem = new LinkedHashMap<>();
            dayItem.put("date", d.toString());
            dayItem.put("dayLabel", d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH));
            dayItem.put("expense", dExp);
            dayItem.put("txCount", cnt);
            dayItem.put("isSelected", d.equals(date));
            rollingWeek.add(dayItem);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("date", date.toString());
        res.put("dayExpense", dayExpense);
        res.put("dayIncome", dayIncome);
        res.put("dayFood", dayFood);
        res.put("topNonFoodCategory", topNonFood.map(FinanceTransaction::getCategoryName).orElse("No Other Expenses"));
        res.put("topNonFoodAmount", topNonFood.map(FinanceTransaction::getAmount).orElse(BigDecimal.ZERO));
        res.put("topNonFoodDescription", topNonFood.map(FinanceTransaction::getDescription).orElse(""));
        res.put("dayTxCount", dayTxs.size());
        res.put("weekStart", weekStart.toString());
        res.put("weekEnd", weekEnd.toString());
        res.put("weekExpense", weekExpense);
        res.put("dailySafeAllowance", dailySafeAllowance);
        res.put("monthBudgetRemaining", remainingBudget);
        res.put("rollingWeek", rollingWeek);
        res.put("transactions", dayTxs);
        return res;
    }

    public Map<String, Object> getMonthlyAnalytics(String owner, int year, int month) {
        YearMonth ym = YearMonth.of(year, month);
        LocalDate start = ym.atDay(1);
        LocalDate end = ym.atEndOfMonth();
        LocalDate today = LocalDate.now(IST);

        List<FinanceTransaction> txs = getTxBetween(owner, start, end);
        List<FinanceCategory> categories = getCategories(owner);
        Map<Long, BigDecimal> budgetMap = getEffectiveBudgetsForMonth(owner, year, month, categories);

        BigDecimal totalExpense = sumByType(txs, "EXPENSE");
        BigDecimal totalIncome = sumByType(txs, "INCOME");
        BigDecimal totalSavings = sumByType(txs, "SAVINGS");
        BigDecimal totalBudget = categories.stream()
            .filter(c -> c.isActive() && "EXPENSE".equals(c.getType()))
            .map(c -> budgetMap.getOrDefault(c.getId(), BigDecimal.ZERO))
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal variance = totalBudget.subtract(totalExpense);
        BigDecimal netCashflow = totalIncome.subtract(totalExpense);

        int totalDays = ym.lengthOfMonth();
        int elapsedDays;
        if (today.getYear() == year && today.getMonthValue() == month) {
            elapsedDays = today.getDayOfMonth();
        } else if (ym.isBefore(YearMonth.from(today))) {
            elapsedDays = totalDays;
        } else {
            elapsedDays = 1;
        }
        BigDecimal avgDailySpend = elapsedDays > 0
            ? totalExpense.divide(BigDecimal.valueOf(elapsedDays), 2, RoundingMode.HALF_UP)
            : BigDecimal.ZERO;
        BigDecimal projectedSpend = avgDailySpend.multiply(BigDecimal.valueOf(totalDays)).setScale(2, RoundingMode.HALF_UP);

        // Group by normalized (name, type) so Combined Household (owner=ALL) merges partner categories seamlessly.
        Map<String, List<FinanceTransaction>> txByCatKey = new LinkedHashMap<>();
        for (FinanceTransaction t : txs) {
            String key = normCatName(t.getCategoryName()) + "::" + normType(t.getType());
            txByCatKey.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
        }

        record MergedBucket(FinanceCategory representative, BigDecimal totalBudget) {}
        Map<String, MergedBucket> mergedByKey = new LinkedHashMap<>();

        for (FinanceCategory c : categories) {
            String cType = normType(c.getType());
            String key = normCatName(c.getName()) + "::" + cType;
            if (!c.isActive() && !txByCatKey.containsKey(key)) continue;

            BigDecimal cBudget = c.isActive()
                ? budgetMap.getOrDefault(c.getId(), c.getDefaultBudget() != null ? c.getDefaultBudget() : BigDecimal.ZERO)
                : BigDecimal.ZERO;

            MergedBucket existing = mergedByKey.get(key);
            if (existing == null) {
                mergedByKey.put(key, new MergedBucket(c, cBudget));
            } else {
                FinanceCategory rep = (!existing.representative().isActive() && c.isActive()) ? c : existing.representative();
                mergedByKey.put(key, new MergedBucket(rep, existing.totalBudget().add(cBudget)));
            }
        }

        List<Map<String, Object>> categoryRows = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        for (Map.Entry<String, MergedBucket> entry : mergedByKey.entrySet()) {
            String key = entry.getKey();
            seenKeys.add(key);
            FinanceCategory c = entry.getValue().representative();
            BigDecimal budget = entry.getValue().totalBudget();
            List<FinanceTransaction> catTxs = txByCatKey.getOrDefault(key, List.of());
            BigDecimal actual = catTxs.stream()
                .map(FinanceTransaction::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

            if ("EXPENSE".equalsIgnoreCase(c.getType())) {
                categoryRows.add(buildCategoryRow(c, budget, actual, totalExpense, catTxs.size()));
            } else if (actual.compareTo(BigDecimal.ZERO) > 0) {
                categoryRows.add(buildCategoryRow(c, budget, actual, totalIncome, catTxs.size()));
            }
        }

        // Catch any orphaned/custom category names from imported transactions not in active list
        for (Map.Entry<String, List<FinanceTransaction>> entry : txByCatKey.entrySet()) {
            if (seenKeys.contains(entry.getKey()) || !entry.getKey().endsWith("::EXPENSE")) continue;
            List<FinanceTransaction> catTxs = entry.getValue();
            BigDecimal actual = sumByType(catTxs, "EXPENSE");
            if (actual.compareTo(BigDecimal.ZERO) > 0) {
                String displayName = catTxs.get(0).getCategoryName() != null && !catTxs.get(0).getCategoryName().isBlank()
                    ? catTxs.get(0).getCategoryName().trim()
                    : "Other";
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("categoryId", null);
                row.put("name", displayName);
                row.put("type", "EXPENSE");
                row.put("icon", "📦");
                row.put("color", "#64748B");
                row.put("budget", BigDecimal.ZERO);
                row.put("actual", actual);
                row.put("difference", actual.negate());
                row.put("percentUsed", 100.0);
                row.put("sharePercent", calcPercent(actual, totalExpense));
                row.put("txCount", catTxs.size());
                row.put("status", "OVER");
                categoryRows.add(row);
            }
        }

        // Week 1..5 breakdown matching calendar weeks starting Sunday (aligns 100% with Excel WEEKNUM-44!)
        Map<Integer, BigDecimal> weekTotals = new LinkedHashMap<>();
        Map<Integer, Integer> weekCounts = new LinkedHashMap<>();
        for (int w = 1; w <= 5; w++) {
            weekTotals.put(w, BigDecimal.ZERO);
            weekCounts.put(w, 0);
        }
        LocalDate firstSundayOffset = start.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
        for (FinanceTransaction t : txs) {
            if (!"EXPENSE".equals(t.getType())) continue;
            long daysFromWeekStart = java.time.temporal.ChronoUnit.DAYS.between(firstSundayOffset, t.getTxDate());
            int weekNum = (int) (daysFromWeekStart / 7) + 1;
            if (weekNum < 1) weekNum = 1;
            if (weekNum > 5) weekNum = 5;
            weekTotals.put(weekNum, weekTotals.get(weekNum).add(t.getAmount()));
            weekCounts.put(weekNum, weekCounts.get(weekNum) + 1);
        }
        List<Map<String, Object>> weeklyBreakdown = new ArrayList<>();
        for (int w = 1; w <= 5; w++) {
            Map<String, Object> wm = new LinkedHashMap<>();
            wm.put("week", "Week " + w);
            wm.put("weekNumber", w);
            wm.put("total", weekTotals.get(w));
            wm.put("txCount", weekCounts.get(w));
            weeklyBreakdown.add(wm);
        }

        // Daily calendar heatmap
        Map<LocalDate, List<FinanceTransaction>> txByDay = txs.stream().collect(Collectors.groupingBy(FinanceTransaction::getTxDate));
        BigDecimal maxDayExp = BigDecimal.ONE;
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            BigDecimal de = sumByType(txByDay.getOrDefault(d, List.of()), "EXPENSE");
            if (de.compareTo(maxDayExp) > 0) maxDayExp = de;
        }
        List<Map<String, Object>> dailySeries = new ArrayList<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            List<FinanceTransaction> dt = txByDay.getOrDefault(d, List.of());
            BigDecimal de = sumByType(dt, "EXPENSE");
            BigDecimal di = sumByType(dt, "INCOME");
            int intensity = 0;
            if (de.compareTo(BigDecimal.ZERO) > 0) {
                double ratio = de.doubleValue() / maxDayExp.doubleValue();
                intensity = ratio > 0.75 ? 4 : (ratio > 0.45 ? 3 : (ratio > 0.18 ? 2 : 1));
            }
            Map<String, Object> dm = new LinkedHashMap<>();
            dm.put("date", d.toString());
            dm.put("day", d.getDayOfMonth());
            dm.put("dayOfWeek", d.getDayOfWeek().getValue() % 7); // 0=Sun..6=Sat
            dm.put("expense", de);
            dm.put("income", di);
            dm.put("txCount", dt.size());
            dm.put("intensity", intensity);
            dailySeries.add(dm);
        }

        // Payment methods split
        Map<String, BigDecimal> paymentSplit = new LinkedHashMap<>();
        for (FinanceTransaction t : txs) {
            if (!"EXPENSE".equals(t.getType())) continue;
            String pm = t.getPaymentMethod() != null ? t.getPaymentMethod() : "UPI";
            paymentSplit.put(pm, paymentSplit.getOrDefault(pm, BigDecimal.ZERO).add(t.getAmount()));
        }

        // Top descriptions
        Map<String, BigDecimal> descSums = new HashMap<>();
        Map<String, Integer> descCounts = new HashMap<>();
        for (FinanceTransaction t : txs) {
            if (!"EXPENSE".equals(t.getType())) continue;
            String key = (t.getDescription() != null && !t.getDescription().isBlank()) ? t.getDescription().trim() : "Untitled";
            descSums.put(key, descSums.getOrDefault(key, BigDecimal.ZERO).add(t.getAmount()));
            descCounts.put(key, descCounts.getOrDefault(key, 0) + 1);
        }
        List<Map<String, Object>> topMerchants = descSums.entrySet().stream()
            .sorted((a, b) -> b.getValue().compareTo(a.getValue()))
            .limit(6)
            .map(e -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("description", e.getKey());
                m.put("total", e.getValue());
                m.put("count", descCounts.get(e.getKey()));
                return m;
            }).toList();

        // Smart insights
        List<Map<String, Object>> insights = buildMonthlyInsights(categoryRows, totalBudget, totalExpense, totalIncome, avgDailySpend, projectedSpend, txs);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("year", year);
        res.put("month", month);
        res.put("monthName", Month.of(month).getDisplayName(TextStyle.FULL, Locale.ENGLISH));
        res.put("totalBudget", totalBudget);
        res.put("totalExpense", totalExpense);
        res.put("totalIncome", totalIncome);
        res.put("totalSavings", totalSavings);
        res.put("variance", variance);
        res.put("netCashflow", netCashflow);
        res.put("budgetUsedPercent", calcPercent(totalExpense, totalBudget));
        res.put("monthElapsedPercent", Math.round((elapsedDays * 1000.0) / totalDays) / 10.0);
        res.put("avgDailySpend", avgDailySpend);
        res.put("projectedSpend", projectedSpend);
        res.put("txCount", txs.size());
        res.put("categories", categoryRows);
        res.put("weeklyBreakdown", weeklyBreakdown);
        res.put("dailySeries", dailySeries);
        res.put("paymentSplit", paymentSplit);
        res.put("topMerchants", topMerchants);
        res.put("insights", insights);
        return res;
    }

    public Map<String, Object> getYearlyAnalytics(String owner, int year) {
        LocalDate start = LocalDate.of(year, 1, 1);
        LocalDate end = LocalDate.of(year, 12, 31);
        List<FinanceTransaction> yearTxs = getTxBetween(owner, start, end);
        List<FinanceCategory> categories = getCategories(owner);
        List<FinanceMonthlyBudget> yearOverrides = isAllOwners(owner)
            ? monthlyBudgetRepo.findByBudgetYear(year)
            : monthlyBudgetRepo.findByOwnerUsernameAndBudgetYear(owner.trim(), year);

        Map<Integer, Map<Long, BigDecimal>> overrideByMonth = new HashMap<>();
        for (FinanceMonthlyBudget mb : yearOverrides) {
            overrideByMonth.computeIfAbsent(mb.getBudgetMonth(), k -> new HashMap<>()).put(mb.getCategoryId(), mb.getBudgetAmount());
        }

        BigDecimal defaultTotalMonthlyBudget = categories.stream()
            .filter(c -> c.isActive() && "EXPENSE".equals(c.getType()))
            .map(c -> c.getDefaultBudget() != null ? c.getDefaultBudget() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<Map<String, Object>> monthlyTrend = new ArrayList<>();
        BigDecimal annualExpense = BigDecimal.ZERO;
        BigDecimal annualIncome = BigDecimal.ZERO;
        BigDecimal annualSavings = BigDecimal.ZERO;
        BigDecimal annualBudget = BigDecimal.ZERO;
        BigDecimal prevExpense = null;

        String highestMonthName = "-";
        BigDecimal highestMonthAmount = BigDecimal.ZERO;
        String lowestNonZeroMonth = "-";
        BigDecimal lowestMonthAmount = null;

        Map<Integer, List<FinanceTransaction>> byMonth = yearTxs.stream()
            .collect(Collectors.groupingBy(t -> t.getTxDate().getMonthValue()));

        for (int m = 1; m <= 12; m++) {
            List<FinanceTransaction> mTxs = byMonth.getOrDefault(m, List.of());
            BigDecimal mExp = sumByType(mTxs, "EXPENSE");
            BigDecimal mInc = sumByType(mTxs, "INCOME");
            BigDecimal mSav = sumByType(mTxs, "SAVINGS");

            Map<Long, BigDecimal> ov = overrideByMonth.getOrDefault(m, Map.of());
            BigDecimal mBudget = BigDecimal.ZERO;
            for (FinanceCategory c : categories) {
                if (c.isActive() && "EXPENSE".equals(c.getType())) {
                    mBudget = mBudget.add(ov.getOrDefault(c.getId(), c.getDefaultBudget() != null ? c.getDefaultBudget() : BigDecimal.ZERO));
                }
            }
            if (mBudget.compareTo(BigDecimal.ZERO) == 0) mBudget = defaultTotalMonthlyBudget;

            Double momDelta = null;
            if (prevExpense != null && prevExpense.compareTo(BigDecimal.ZERO) > 0) {
                momDelta = Math.round(((mExp.subtract(prevExpense)).doubleValue() / prevExpense.doubleValue()) * 1000.0) / 10.0;
            }
            prevExpense = mExp;

            String shortLabel = Month.of(m).getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
            if (mExp.compareTo(highestMonthAmount) > 0) {
                highestMonthAmount = mExp;
                highestMonthName = shortLabel;
            }
            if (mExp.compareTo(BigDecimal.ZERO) > 0 && (lowestMonthAmount == null || mExp.compareTo(lowestMonthAmount) < 0)) {
                lowestMonthAmount = mExp;
                lowestNonZeroMonth = shortLabel;
            }

            annualExpense = annualExpense.add(mExp);
            annualIncome = annualIncome.add(mInc);
            annualSavings = annualSavings.add(mSav);
            annualBudget = annualBudget.add(mBudget);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month", m);
            row.put("label", shortLabel);
            row.put("fullLabel", Month.of(m).getDisplayName(TextStyle.FULL, Locale.ENGLISH));
            row.put("budget", mBudget);
            row.put("expense", mExp);
            row.put("income", mInc);
            row.put("savings", mSav);
            row.put("netCashflow", mInc.subtract(mExp));
            row.put("variance", mBudget.subtract(mExp));
            row.put("txCount", mTxs.size());
            row.put("momDeltaPercent", momDelta);
            monthlyTrend.add(row);
        }

        // Category x Month matrix merged across owners in Combined Household view
        Map<String, FinanceCategory> mergedExpenseCats = new LinkedHashMap<>();
        Map<Long, String> catIdToNormName = new HashMap<>();
        for (FinanceCategory c : categories) {
            if (!"EXPENSE".equalsIgnoreCase(c.getType())) continue;
            String key = normCatName(c.getName());
            if (c.getId() != null) {
                catIdToNormName.put(c.getId(), key);
            }
            FinanceCategory existing = mergedExpenseCats.get(key);
            if (existing == null || (!existing.isActive() && c.isActive())) {
                mergedExpenseCats.put(key, c);
            }
        }

        Map<String, BigDecimal[]> monthsByCatKey = new LinkedHashMap<>();
        Map<String, BigDecimal> totalByCatKey = new LinkedHashMap<>();
        Map<String, String> orphanDisplayNames = new LinkedHashMap<>();
        for (String key : mergedExpenseCats.keySet()) {
            BigDecimal[] arr = new BigDecimal[12];
            Arrays.fill(arr, BigDecimal.ZERO);
            monthsByCatKey.put(key, arr);
            totalByCatKey.put(key, BigDecimal.ZERO);
        }

        for (FinanceTransaction t : yearTxs) {
            if (!"EXPENSE".equals(t.getType())) continue;
            String key = t.getCategoryId() != null && catIdToNormName.containsKey(t.getCategoryId())
                ? catIdToNormName.get(t.getCategoryId())
                : normCatName(t.getCategoryName());
            if (!monthsByCatKey.containsKey(key)) {
                BigDecimal[] arr = new BigDecimal[12];
                Arrays.fill(arr, BigDecimal.ZERO);
                monthsByCatKey.put(key, arr);
                totalByCatKey.put(key, BigDecimal.ZERO);
                String raw = t.getCategoryName() != null && !t.getCategoryName().isBlank() ? t.getCategoryName().trim() : "Other";
                orphanDisplayNames.put(key, raw);
            }
            int idx = t.getTxDate().getMonthValue() - 1;
            monthsByCatKey.get(key)[idx] = monthsByCatKey.get(key)[idx].add(t.getAmount());
            totalByCatKey.put(key, totalByCatKey.get(key).add(t.getAmount()));
        }

        List<Map<String, Object>> categoryMatrix = new ArrayList<>();
        for (String key : monthsByCatKey.keySet()) {
            FinanceCategory c = mergedExpenseCats.get(key);
            BigDecimal catYearTotal = totalByCatKey.getOrDefault(key, BigDecimal.ZERO);
            if (c != null && !c.isActive() && catYearTotal.compareTo(BigDecimal.ZERO) == 0) continue;

            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("categoryId", c != null ? c.getId() : null);
            cm.put("name", c != null ? c.getName() : orphanDisplayNames.getOrDefault(key, "Other"));
            cm.put("icon", c != null ? c.getIcon() : "📦");
            cm.put("color", c != null ? c.getColor() : "#64748B");
            cm.put("monthlyAmounts", Arrays.asList(monthsByCatKey.get(key)));
            cm.put("annualTotal", catYearTotal);
            cm.put("sharePercent", calcPercent(catYearTotal, annualExpense));
            categoryMatrix.add(cm);
        }

        long activeMonths = monthlyTrend.stream().filter(m -> ((BigDecimal) m.get("expense")).compareTo(BigDecimal.ZERO) > 0).count();
        BigDecimal avgActiveMonthly = activeMonths > 0
            ? annualExpense.divide(BigDecimal.valueOf(activeMonths), 2, RoundingMode.HALF_UP)
            : BigDecimal.ZERO;

        // Multi-year summary
        List<FinanceTransaction> allTxs = getAllTx(owner);
        Set<Integer> yearsSet = new TreeSet<>(Collections.reverseOrder());
        yearsSet.add(year);
        yearsSet.add(LocalDate.now(IST).getYear());
        Map<Integer, List<FinanceTransaction>> txsByYear = new TreeMap<>(Collections.reverseOrder());
        for (FinanceTransaction t : allTxs) {
            int y = t.getTxDate().getYear();
            yearsSet.add(y);
            txsByYear.computeIfAbsent(y, k -> new ArrayList<>()).add(t);
        }
        List<Map<String, Object>> multiYearSummary = new ArrayList<>();
        for (Integer y : yearsSet) {
            List<FinanceTransaction> yt = txsByYear.getOrDefault(y, List.of());
            Map<String, Object> ymRow = new LinkedHashMap<>();
            ymRow.put("year", y);
            ymRow.put("expense", sumByType(yt, "EXPENSE"));
            ymRow.put("income", sumByType(yt, "INCOME"));
            ymRow.put("savings", sumByType(yt, "SAVINGS"));
            ymRow.put("txCount", yt.size());
            multiYearSummary.add(ymRow);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("year", year);
        res.put("annualBudget", annualBudget);
        res.put("annualExpense", annualExpense);
        res.put("annualIncome", annualIncome);
        res.put("annualSavings", annualSavings);
        res.put("annualNetCashflow", annualIncome.subtract(annualExpense));
        res.put("avgMonthlyExpense", avgActiveMonthly);
        res.put("activeMonths", activeMonths);
        res.put("highestMonth", highestMonthName);
        res.put("highestMonthAmount", highestMonthAmount);
        res.put("lowestMonth", lowestNonZeroMonth);
        res.put("lowestMonthAmount", lowestMonthAmount != null ? lowestMonthAmount : BigDecimal.ZERO);
        res.put("totalTxCount", yearTxs.size());
        res.put("monthlyTrend", monthlyTrend);
        res.put("categoryMatrix", categoryMatrix);
        res.put("availableYears", new ArrayList<>(yearsSet));
        res.put("multiYearSummary", multiYearSummary);
        return res;
    }

    private Map<String, Object> buildCategoryRow(FinanceCategory c, BigDecimal budget, BigDecimal actual, BigDecimal totalOfType, int txCount) {
        BigDecimal diff = budget.subtract(actual);
        double pctUsed = calcPercent(actual, budget);
        String status = "UNDER";
        if (budget.compareTo(BigDecimal.ZERO) > 0) {
            if (actual.compareTo(budget) > 0) status = "OVER";
            else if (pctUsed >= 85.0) status = "NEAR_LIMIT";
        } else if (actual.compareTo(BigDecimal.ZERO) > 0) {
            status = "UNBUDGETED";
        }

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("categoryId", c.getId());
        row.put("name", c.getName());
        row.put("type", c.getType());
        row.put("icon", c.getIcon());
        row.put("color", c.getColor());
        row.put("budget", budget);
        row.put("actual", actual);
        row.put("difference", diff);
        row.put("percentUsed", pctUsed);
        row.put("sharePercent", calcPercent(actual, totalOfType));
        row.put("txCount", txCount);
        row.put("status", status);
        return row;
    }

    private List<Map<String, Object>> buildMonthlyInsights(
            List<Map<String, Object>> categoryRows,
            BigDecimal totalBudget, BigDecimal totalExpense, BigDecimal totalIncome,
            BigDecimal avgDaily, BigDecimal projected, List<FinanceTransaction> txs) {

        List<Map<String, Object>> insights = new ArrayList<>();

        List<Map<String, Object>> overCats = categoryRows.stream()
            .filter(r -> "EXPENSE".equals(r.get("type")) && "OVER".equals(r.get("status")))
            .sorted((a, b) -> ((BigDecimal) a.get("difference")).compareTo((BigDecimal) b.get("difference")))
            .toList();

        if (!overCats.isEmpty()) {
            Map<String, Object> worst = overCats.get(0);
            BigDecimal overBy = ((BigDecimal) worst.get("difference")).abs();
            insights.add(Map.of(
                "severity", "ALERT",
                "title", worst.get("name") + " exceeded budget",
                "detail", String.format("₹%,.0f spent vs ₹%,.0f planned (₹%,.0f over).",
                    ((BigDecimal) worst.get("actual")).doubleValue(),
                    ((BigDecimal) worst.get("budget")).doubleValue(),
                    overBy.doubleValue())
            ));
        }

        categoryRows.stream()
            .filter(r -> "EXPENSE".equals(r.get("type")) && ((BigDecimal) r.get("actual")).compareTo(BigDecimal.ZERO) > 0)
            .max(Comparator.comparing(r -> (BigDecimal) r.get("actual")))
            .ifPresent(top -> insights.add(Map.of(
                "severity", "INFO",
                "title", "Top category: " + top.get("icon") + " " + top.get("name"),
                "detail", String.format("Accounts for %.1f%% of monthly spending (₹%,.0f across %s entries).",
                    (Double) top.get("sharePercent"),
                    ((BigDecimal) top.get("actual")).doubleValue(),
                    top.get("txCount"))
            )));

        txs.stream()
            .filter(t -> "EXPENSE".equals(t.getType()))
            .max(Comparator.comparing(FinanceTransaction::getAmount))
            .ifPresent(maxTx -> insights.add(Map.of(
                "severity", "NEUTRAL",
                "title", "Largest single outlay",
                "detail", String.format("%s (%s) — ₹%,.0f on %s.",
                    maxTx.getDescription(), maxTx.getCategoryName(), maxTx.getAmount().doubleValue(), maxTx.getTxDate())
            )));

        if (totalBudget.compareTo(BigDecimal.ZERO) > 0) {
            if (totalExpense.compareTo(totalBudget) <= 0) {
                insights.add(Map.of(
                    "severity", "POSITIVE",
                    "title", "Within monthly budget",
                    "detail", String.format("₹%,.0f remaining under your ₹%,.0f budget cap. Daily pace: ₹%,.0f/day.",
                        totalBudget.subtract(totalExpense).doubleValue(), totalBudget.doubleValue(), avgDaily.doubleValue())
                ));
            } else {
                insights.add(Map.of(
                    "severity", "WARN",
                    "title", "Monthly budget overrun",
                    "detail", String.format("Total spend ₹%,.0f is ₹%,.0f above your ₹%,.0f monthly plan (Projected: ₹%,.0f).",
                        totalExpense.doubleValue(), totalExpense.subtract(totalBudget).doubleValue(),
                        totalBudget.doubleValue(), projected.doubleValue())
                ));
            }
        }
        return insights;
    }

    private BigDecimal sumByType(List<FinanceTransaction> txs, String type) {
        return txs.stream()
            .filter(t -> type.equalsIgnoreCase(t.getType()))
            .map(FinanceTransaction::getAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private double calcPercent(BigDecimal part, BigDecimal whole) {
        if (whole == null || whole.compareTo(BigDecimal.ZERO) <= 0 || part == null) return 0.0;
        return Math.round((part.doubleValue() / whole.doubleValue()) * 1000.0) / 10.0;
    }
}
