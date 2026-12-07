package com.fintrack.backend.repository;

import com.fintrack.backend.model.FinanceMonthlyBudget;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface FinanceMonthlyBudgetRepository extends JpaRepository<FinanceMonthlyBudget, Long> {
    List<FinanceMonthlyBudget> findByOwnerUsernameAndBudgetYearAndBudgetMonth(String ownerUsername, Integer budgetYear, Integer budgetMonth);
    List<FinanceMonthlyBudget> findByOwnerUsernameAndBudgetYear(String ownerUsername, Integer budgetYear);
    List<FinanceMonthlyBudget> findByBudgetYearAndBudgetMonth(Integer budgetYear, Integer budgetMonth);
    List<FinanceMonthlyBudget> findByBudgetYear(Integer budgetYear);
    Optional<FinanceMonthlyBudget> findByOwnerUsernameAndCategoryIdAndBudgetYearAndBudgetMonth(String ownerUsername, Long categoryId, Integer budgetYear, Integer budgetMonth);
    void deleteByCategoryId(Long categoryId);
}
