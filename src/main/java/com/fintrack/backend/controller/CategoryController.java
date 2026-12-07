package com.fintrack.backend.controller;

import com.fintrack.backend.model.FinanceCategory;
import com.fintrack.backend.repository.FinanceCategoryRepository;
import com.fintrack.backend.repository.FinanceMonthlyBudgetRepository;
import com.fintrack.backend.repository.FinanceTransactionRepository;
import com.fintrack.backend.service.FinanceSeedService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

@RestController
@RequestMapping("/api/categories")
@CrossOrigin(origins = "*")
public class CategoryController {

    @Autowired private FinanceCategoryRepository categoryRepo;
    @Autowired private FinanceTransactionRepository txRepo;
    @Autowired private FinanceMonthlyBudgetRepository monthlyBudgetRepo;
    @Autowired private FinanceSeedService seedService;

    @GetMapping
    public List<Map<String, Object>> listCategories(
            @RequestParam(defaultValue = "Soham") String owner,
            @RequestParam(defaultValue = "false") boolean includeArchived) {

        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));
        List<FinanceCategory> cats = "ALL".equalsIgnoreCase(owner.trim())
            ? categoryRepo.findAllByOrderBySortOrderAscNameAsc()
            : categoryRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc(owner.trim());

        List<Map<String, Object>> out = new ArrayList<>();
        for (FinanceCategory c : cats) {
            if (!includeArchived && !c.isActive()) continue;
            long txCount = txRepo.countByCategoryId(c.getId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", c.getId());
            row.put("ownerUsername", c.getOwnerUsername());
            row.put("name", c.getName());
            row.put("type", c.getType());
            row.put("icon", c.getIcon());
            row.put("color", c.getColor());
            row.put("defaultBudget", c.getDefaultBudget());
            row.put("sortOrder", c.getSortOrder());
            row.put("active", c.isActive());
            row.put("transactionCount", txCount);
            out.add(row);
        }
        return out;
    }

    @PostMapping
    public ResponseEntity<?> createCategory(@RequestBody Map<String, Object> payload) {
        String owner = str(payload.get("ownerUsername"), "Soham");
        if ("ALL".equalsIgnoreCase(owner)) owner = "Soham";
        String name = str(payload.get("name"), "");
        String type = str(payload.get("type"), "EXPENSE").toUpperCase();

        if (name.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Category name is required"));
        }

        if (categoryRepo.findByOwnerUsernameAndNameIgnoreCaseAndTypeIgnoreCase(owner, name, type).isPresent()) {
            return ResponseEntity.badRequest().body(Map.of("message", "A category named '" + name + "' already exists for " + type));
        }

        List<FinanceCategory> existing = categoryRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc(owner);
        int nextOrder = existing.stream().mapToInt(c -> c.getSortOrder() != null ? c.getSortOrder() : 0).max().orElse(0) + 1;

        FinanceCategory cat = new FinanceCategory();
        cat.setOwnerUsername(owner);
        cat.setName(name);
        cat.setType(type);
        cat.setIcon(str(payload.get("icon"), "📌"));
        cat.setColor(str(payload.get("color"), "#0F766E"));
        cat.setDefaultBudget(parseDecimal(payload.get("defaultBudget"), BigDecimal.ZERO));
        cat.setSortOrder(payload.containsKey("sortOrder") ? Integer.parseInt(payload.get("sortOrder").toString()) : nextOrder);
        cat.setActive(true);

        FinanceCategory saved = categoryRepo.save(cat);
        return ResponseEntity.ok(saved);
    }

    @PutMapping("/{id}")
    @Transactional
    public ResponseEntity<?> updateCategory(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        FinanceCategory cat = categoryRepo.findById(id).orElse(null);
        if (cat == null) return ResponseEntity.notFound().build();

        String oldName = cat.getName();
        if (payload.containsKey("name")) {
            String newName = str(payload.get("name"), "");
            if (newName.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("message", "Category name cannot be empty"));
            }
            cat.setName(newName);
        }
        if (payload.containsKey("type")) cat.setType(str(payload.get("type"), cat.getType()).toUpperCase());
        if (payload.containsKey("icon")) cat.setIcon(str(payload.get("icon"), cat.getIcon()));
        if (payload.containsKey("color")) cat.setColor(str(payload.get("color"), cat.getColor()));
        if (payload.containsKey("defaultBudget")) cat.setDefaultBudget(parseDecimal(payload.get("defaultBudget"), cat.getDefaultBudget()));
        if (payload.containsKey("sortOrder")) cat.setSortOrder(Integer.parseInt(payload.get("sortOrder").toString()));
        if (payload.containsKey("active")) cat.setActive(Boolean.parseBoolean(payload.get("active").toString()));

        FinanceCategory saved = categoryRepo.save(cat);
        if (!oldName.equals(saved.getName())) {
            txRepo.updateCategoryNameByCategoryId(saved.getId(), saved.getName());
        }
        return ResponseEntity.ok(saved);
    }

    @PutMapping("/reorder")
    @Transactional
    public ResponseEntity<?> reorderCategories(@RequestBody List<Map<String, Object>> orderList) {
        for (Map<String, Object> item : orderList) {
            if (item.get("id") == null || item.get("sortOrder") == null) continue;
            Long id = Long.valueOf(item.get("id").toString());
            Integer order = Integer.valueOf(item.get("sortOrder").toString());
            categoryRepo.findById(id).ifPresent(c -> {
                c.setSortOrder(order);
                categoryRepo.save(c);
            });
        }
        return ResponseEntity.ok(Map.of("message", "Order saved"));
    }

    @DeleteMapping("/{id}")
    @Transactional
    public ResponseEntity<?> deleteCategory(
            @PathVariable Long id,
            @RequestParam(required = false) Long reassignToCategoryId,
            @RequestParam(defaultValue = "false") boolean deleteTransactions,
            @RequestParam(defaultValue = "false") boolean archiveOnly) {

        FinanceCategory cat = categoryRepo.findById(id).orElse(null);
        if (cat == null) return ResponseEntity.notFound().build();

        if (archiveOnly) {
            cat.setActive(false);
            categoryRepo.save(cat);
            return ResponseEntity.ok(Map.of("message", "Category archived", "archived", true));
        }

        long txCount = txRepo.countByCategoryId(id);
        if (txCount > 0) {
            if (reassignToCategoryId != null && !reassignToCategoryId.equals(id)) {
                FinanceCategory target = categoryRepo.findById(reassignToCategoryId).orElse(null);
                if (target == null) {
                    return ResponseEntity.badRequest().body(Map.of("message", "Target replacement category not found"));
                }
                txRepo.reassignCategory(id, target.getId(), target.getName(), target.getType());
            } else if (deleteTransactions) {
                txRepo.deleteByCategoryId(id);
            } else {
                return ResponseEntity.badRequest().body(Map.of(
                    "message", "Category has " + txCount + " transaction(s). Choose a replacement category, archive it, or confirm deleting its transactions.",
                    "transactionCount", txCount,
                    "requiresAction", true
                ));
            }
        }

        monthlyBudgetRepo.deleteByCategoryId(id);
        categoryRepo.deleteById(id);
        return ResponseEntity.ok(Map.of("message", "Category deleted permanently", "deletedId", id));
    }

    private String str(Object obj, String def) {
        return obj == null ? def : obj.toString().trim();
    }

    private BigDecimal parseDecimal(Object obj, BigDecimal def) {
        if (obj == null || obj.toString().isBlank()) return def;
        return new BigDecimal(obj.toString().trim());
    }
}
