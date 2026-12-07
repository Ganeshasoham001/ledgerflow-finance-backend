package com.fintrack.backend.controller;

import com.fintrack.backend.model.FinanceCategory;
import com.fintrack.backend.model.FinanceMonthlyBudget;
import com.fintrack.backend.model.FinanceTransaction;
import com.fintrack.backend.repository.FinanceCategoryRepository;
import com.fintrack.backend.repository.FinanceMonthlyBudgetRepository;
import com.fintrack.backend.repository.FinanceTransactionRepository;
import com.fintrack.backend.service.ExcelParserService;
import com.fintrack.backend.service.FinanceSeedService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

@RestController
@RequestMapping("/api/transactions")
@CrossOrigin(origins = "*")
public class TransactionController {

    @Autowired private FinanceTransactionRepository txRepo;
    @Autowired private FinanceCategoryRepository categoryRepo;
    @Autowired private FinanceMonthlyBudgetRepository monthlyBudgetRepo;
    @Autowired private ExcelParserService excelParserService;
    @Autowired private FinanceSeedService seedService;

    @GetMapping
    public Map<String, Object> listTransactions(
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String categoryName,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String paymentMethod,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) BigDecimal minAmount,
            @RequestParam(required = false) BigDecimal maxAmount) {

        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));

        LocalDate rangeStart = null;
        LocalDate rangeEnd = null;
        if (date != null && !date.isBlank()) {
            rangeStart = LocalDate.parse(date.trim());
            rangeEnd = rangeStart;
        } else if (startDate != null && !startDate.isBlank() && endDate != null && !endDate.isBlank()) {
            rangeStart = LocalDate.parse(startDate.trim());
            rangeEnd = LocalDate.parse(endDate.trim());
        } else if (year != null && month != null) {
            YearMonth ym = YearMonth.of(year, month);
            rangeStart = ym.atDay(1);
            rangeEnd = ym.atEndOfMonth();
        } else if (year != null) {
            rangeStart = LocalDate.of(year, 1, 1);
            rangeEnd = LocalDate.of(year, 12, 31);
        }

        boolean allOwners = "ALL".equalsIgnoreCase(owner.trim());
        List<FinanceTransaction> base;
        if (rangeStart != null && rangeEnd != null) {
            base = allOwners
                ? txRepo.findByTxDateBetweenOrderByTxDateDescIdDesc(rangeStart, rangeEnd)
                : txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(owner.trim(), rangeStart, rangeEnd);
        } else {
            base = allOwners
                ? txRepo.findAllByOrderByTxDateDescIdDesc()
                : txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc(owner.trim());
        }

        String q = search != null ? search.trim().toLowerCase() : "";
        List<FinanceTransaction> filtered = base.stream().filter(t -> {
            if (categoryId != null && !categoryId.equals(t.getCategoryId())) return false;
            if (categoryName != null && !categoryName.isBlank() && !"All".equalsIgnoreCase(categoryName.trim())) {
                if (!categoryName.trim().equalsIgnoreCase(t.getCategoryName())) return false;
            }
            if (type != null && !type.isBlank() && !"ALL".equalsIgnoreCase(type.trim())) {
                if (!type.trim().equalsIgnoreCase(t.getType())) return false;
            }
            if (paymentMethod != null && !paymentMethod.isBlank() && !"ALL".equalsIgnoreCase(paymentMethod.trim())) {
                if (!paymentMethod.trim().equalsIgnoreCase(t.getPaymentMethod())) return false;
            }
            if (minAmount != null && t.getAmount().compareTo(minAmount) < 0) return false;
            if (maxAmount != null && t.getAmount().compareTo(maxAmount) > 0) return false;
            if (!q.isEmpty()) {
                String haystack = (
                    (t.getDescription() != null ? t.getDescription() : "") + " " +
                    (t.getCategoryName() != null ? t.getCategoryName() : "") + " " +
                    (t.getNotes() != null ? t.getNotes() : "") + " " +
                    (t.getTags() != null ? t.getTags() : "")
                ).toLowerCase();
                if (!haystack.contains(q)) return false;
            }
            return true;
        }).toList();

        BigDecimal totalExpense = filtered.stream().filter(t -> "EXPENSE".equals(t.getType())).map(FinanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalIncome = filtered.stream().filter(t -> "INCOME".equals(t.getType())).map(FinanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalSavings = filtered.stream().filter(t -> "SAVINGS".equals(t.getType())).map(FinanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("transactions", filtered);
        resp.put("count", filtered.size());
        resp.put("totalExpense", totalExpense);
        resp.put("totalIncome", totalIncome);
        resp.put("totalSavings", totalSavings);
        return resp;
    }

    @PostMapping
    public ResponseEntity<?> createTransaction(@RequestBody Map<String, Object> payload) {
        try {
            FinanceTransaction tx = buildTransactionFromPayload(new FinanceTransaction(), payload);
            tx.setSource("MANUAL");
            tx.setCreatedAt(Instant.now());
            tx.setUpdatedAt(Instant.now());
            return ResponseEntity.ok(txRepo.save(tx));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/bulk")
    @Transactional
    public ResponseEntity<?> createBulk(@RequestBody List<Map<String, Object>> rows) {
        try {
            List<FinanceTransaction> saved = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                FinanceTransaction tx = buildTransactionFromPayload(new FinanceTransaction(), row);
                tx.setSource("BULK");
                tx.setCreatedAt(Instant.now());
                tx.setUpdatedAt(Instant.now());
                saved.add(txRepo.save(tx));
            }
            return ResponseEntity.ok(Map.of("importedCount", saved.size(), "transactions", saved));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> updateTransaction(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        FinanceTransaction existing = txRepo.findById(id).orElse(null);
        if (existing == null) return ResponseEntity.notFound().build();
        try {
            FinanceTransaction updated = buildTransactionFromPayload(existing, payload);
            updated.setUpdatedAt(Instant.now());
            return ResponseEntity.ok(txRepo.save(updated));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> deleteTransaction(@PathVariable Long id) {
        if (!txRepo.existsById(id)) return ResponseEntity.notFound().build();
        txRepo.deleteById(id);
        return ResponseEntity.ok(Map.of("message", "Transaction deleted", "id", id));
    }

    @GetMapping("/suggestions")
    public List<Map<String, Object>> getQuickSuggestions(@RequestParam(defaultValue = "Soham") String owner) {
        List<FinanceTransaction> all = "ALL".equalsIgnoreCase(owner)
            ? txRepo.findAllByOrderByTxDateDescIdDesc()
            : txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc(owner);

        Map<String, List<FinanceTransaction>> grouped = new LinkedHashMap<>();
        for (FinanceTransaction t : all) {
            if (t.getDescription() == null || t.getDescription().isBlank()) continue;
            grouped.computeIfAbsent(t.getDescription().trim(), k -> new ArrayList<>()).add(t);
        }

        return grouped.entrySet().stream()
            .sorted((a, b) -> Integer.compare(b.getValue().size(), a.getValue().size()))
            .limit(10)
            .map(e -> {
                FinanceTransaction latest = e.getValue().get(0);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("description", e.getKey());
                m.put("categoryId", latest.getCategoryId());
                m.put("categoryName", latest.getCategoryName());
                m.put("type", latest.getType());
                m.put("amount", latest.getAmount());
                m.put("paymentMethod", latest.getPaymentMethod());
                m.put("frequency", e.getValue().size());
                return m;
            }).toList();
    }

    @PostMapping(value = "/import-file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public ResponseEntity<?> importSpreadsheet(
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(defaultValue = "true") boolean importBudgets) {
        try {
            String filename = file.getOriginalFilename() != null ? file.getOriginalFilename().toLowerCase() : "";
            String targetOwner = "ALL".equalsIgnoreCase(owner) ? "Soham" : owner.trim();
            seedService.ensureUserInitialized(targetOwner, false);

            List<ExcelParserService.ParsedTransactionRow> txRows;
            List<ExcelParserService.ParsedBudgetRow> budgetRows = List.of();

            if (filename.endsWith(".csv")) {
                txRows = excelParserService.parseCsv(file.getInputStream());
            } else {
                ExcelParserService.ParsedWorkbook wb = excelParserService.parseXlsx(file.getInputStream());
                txRows = wb.transactions();
                budgetRows = wb.budgets();
            }

            List<FinanceCategory> cats = categoryRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc(targetOwner);
            Map<String, FinanceCategory> catByName = new HashMap<>();
            for (FinanceCategory c : cats) {
                catByName.put(c.getName().toLowerCase(), c);
            }

            int createdCategories = 0;
            for (ExcelParserService.ParsedTransactionRow row : txRows) {
                if (!catByName.containsKey(row.category().toLowerCase())) {
                    FinanceCategory nc = new FinanceCategory();
                    nc.setOwnerUsername(targetOwner);
                    nc.setName(row.category());
                    nc.setType(row.type());
                    nc.setIcon("📌");
                    nc.setColor("#0F766E");
                    nc.setDefaultBudget(BigDecimal.ZERO);
                    nc.setSortOrder(cats.size() + (++createdCategories));
                    nc = categoryRepo.save(nc);
                    catByName.put(nc.getName().toLowerCase(), nc);
                }
            }

            int importedTx = 0;
            Set<YearMonth> touchedMonths = new HashSet<>();
            for (ExcelParserService.ParsedTransactionRow row : txRows) {
                FinanceCategory cat = catByName.get(row.category().toLowerCase());
                FinanceTransaction tx = new FinanceTransaction();
                tx.setOwnerUsername(targetOwner);
                tx.setTxDate(row.date());
                tx.setDescription(row.description());
                tx.setCategoryId(cat != null ? cat.getId() : null);
                tx.setCategoryName(cat != null ? cat.getName() : row.category());
                tx.setType(row.type());
                tx.setAmount(row.amount());
                tx.setPaymentMethod(row.paymentMethod());
                tx.setNotes(row.notes());
                tx.setSource("EXCEL_IMPORT");
                txRepo.save(tx);
                importedTx++;
                touchedMonths.add(YearMonth.from(row.date()));
            }

            int importedBudgets = 0;
            if (importBudgets && !budgetRows.isEmpty() && !touchedMonths.isEmpty()) {
                YearMonth primaryMonth = touchedMonths.iterator().next();
                for (ExcelParserService.ParsedBudgetRow br : budgetRows) {
                    FinanceCategory cat = catByName.get(br.category().toLowerCase());
                    if (cat == null) {
                        cat = new FinanceCategory();
                        cat.setOwnerUsername(targetOwner);
                        cat.setName(br.category());
                        cat.setType("EXPENSE");
                        cat.setIcon("📌");
                        cat.setColor("#0F766E");
                        cat.setDefaultBudget(br.budget());
                        cat = categoryRepo.save(cat);
                        catByName.put(cat.getName().toLowerCase(), cat);
                        createdCategories++;
                    }
                    FinanceMonthlyBudget mb = monthlyBudgetRepo
                        .findByOwnerUsernameAndCategoryIdAndBudgetYearAndBudgetMonth(targetOwner, cat.getId(), primaryMonth.getYear(), primaryMonth.getMonthValue())
                        .orElseGet(FinanceMonthlyBudget::new);
                    mb.setOwnerUsername(targetOwner);
                    mb.setCategoryId(cat.getId());
                    mb.setBudgetYear(primaryMonth.getYear());
                    mb.setBudgetMonth(primaryMonth.getMonthValue());
                    mb.setBudgetAmount(br.budget());
                    mb.setNotes("Imported from " + file.getOriginalFilename());
                    mb.setUpdatedAt(Instant.now());
                    monthlyBudgetRepo.save(mb);
                    importedBudgets++;
                }
            }

            return ResponseEntity.ok(Map.of(
                "importedTransactions", importedTx,
                "importedBudgets", importedBudgets,
                "createdCategories", createdCategories
            ));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", "Failed to parse spreadsheet: " + e.getMessage()));
        }
    }

    @GetMapping("/export-csv")
    public ResponseEntity<byte[]> exportCsv(
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month) {

        Map<String, Object> data = listTransactions(owner, null, null, null, year, month, null, null, null, null, null, null, null);
        @SuppressWarnings("unchecked")
        List<FinanceTransaction> list = (List<FinanceTransaction>) data.get("transactions");

        StringBuilder sb = new StringBuilder("Date,Description,Category,Type,Amount,PaymentMethod,Notes,Tags\n");
        for (FinanceTransaction t : list) {
            sb.append(csvEsc(t.getTxDate().toString())).append(",")
              .append(csvEsc(t.getDescription())).append(",")
              .append(csvEsc(t.getCategoryName())).append(",")
              .append(csvEsc(t.getType())).append(",")
              .append(t.getAmount()).append(",")
              .append(csvEsc(t.getPaymentMethod())).append(",")
              .append(csvEsc(t.getNotes())).append(",")
              .append(csvEsc(t.getTags())).append("\n");
        }

        String fname = "ledger-" + (year != null ? year : "all") + (month != null ? String.format("-%02d", month) : "") + ".csv";
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fname + "\"")
            .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
            .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private FinanceTransaction buildTransactionFromPayload(FinanceTransaction tx, Map<String, Object> payload) {
        String owner = payload.get("ownerUsername") != null ? payload.get("ownerUsername").toString().trim() : tx.getOwnerUsername();
        if (owner == null || owner.isBlank() || "ALL".equalsIgnoreCase(owner)) owner = "Soham";
        tx.setOwnerUsername(owner);

        if (payload.get("txDate") != null) {
            tx.setTxDate(LocalDate.parse(payload.get("txDate").toString().trim()));
        } else if (tx.getTxDate() == null) {
            tx.setTxDate(LocalDate.now());
        }

        String desc = payload.get("description") != null ? payload.get("description").toString().trim() : tx.getDescription();
        if (desc == null || desc.isBlank()) throw new IllegalArgumentException("Description is required");
        tx.setDescription(desc);

        if (payload.get("amount") != null) {
            BigDecimal amt = new BigDecimal(payload.get("amount").toString().trim());
            if (amt.compareTo(BigDecimal.ZERO) <= 0) throw new IllegalArgumentException("Amount must be greater than zero");
            tx.setAmount(amt);
        } else if (tx.getAmount() == null) {
            throw new IllegalArgumentException("Amount is required");
        }

        Long catId = payload.get("categoryId") != null && !payload.get("categoryId").toString().isBlank()
            ? Long.valueOf(payload.get("categoryId").toString())
            : tx.getCategoryId();

        if (catId != null) {
            FinanceCategory cat = categoryRepo.findById(catId).orElse(null);
            if (cat != null) {
                tx.setCategoryId(cat.getId());
                tx.setCategoryName(cat.getName());
                if (payload.get("type") == null) {
                    tx.setType(cat.getType());
                }
            }
        }
        if (tx.getCategoryName() == null && payload.get("categoryName") != null) {
            tx.setCategoryName(payload.get("categoryName").toString().trim());
        }
        if (tx.getCategoryName() == null) {
            tx.setCategoryName("Other");
        }

        if (payload.get("type") != null) {
            tx.setType(payload.get("type").toString().trim().toUpperCase());
        }
        if (payload.get("paymentMethod") != null) {
            tx.setPaymentMethod(payload.get("paymentMethod").toString().trim().toUpperCase());
        }
        if (payload.containsKey("notes")) {
            tx.setNotes(payload.get("notes") != null ? payload.get("notes").toString().trim() : null);
        }
        if (payload.containsKey("tags")) {
            tx.setTags(payload.get("tags") != null ? payload.get("tags").toString().trim() : null);
        }
        if (payload.containsKey("recurring")) {
            tx.setRecurring(Boolean.parseBoolean(payload.get("recurring").toString()));
        }
        return tx;
    }

    private String csvEsc(String val) {
        if (val == null) return "";
        String cleaned = val.replace("\"", "\"\"");
        if (cleaned.contains(",") || cleaned.contains("\"") || cleaned.contains("\n")) {
            return "\"" + cleaned + "\"";
        }
        return cleaned;
    }
}
