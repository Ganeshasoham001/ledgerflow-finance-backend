package com.fintrack.backend.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.Instant;

@Data
@Entity
@Table(
    name = "fin_monthly_budgets",
    uniqueConstraints = @UniqueConstraint(columnNames = {"owner_username", "category_id", "budget_year", "budget_month"})
)
public class FinanceMonthlyBudget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_username", nullable = false)
    private String ownerUsername = "Soham";

    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    @Column(name = "budget_year", nullable = false)
    private Integer budgetYear;

    @Column(name = "budget_month", nullable = false)
    private Integer budgetMonth;

    @Column(precision = 12, scale = 2, nullable = false)
    private BigDecimal budgetAmount = BigDecimal.ZERO;

    @Column(length = 500)
    private String notes;

    private Instant updatedAt = Instant.now();
}
