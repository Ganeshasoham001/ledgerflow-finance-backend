package com.fintrack.backend.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.Instant;

@Data
@Entity
@Table(name = "fin_categories")
public class FinanceCategory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_username", nullable = false)
    private String ownerUsername = "Soham";

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String type = "EXPENSE"; // EXPENSE, INCOME, SAVINGS

    private String icon = "📦";

    private String color = "#0F766E";

    @Column(precision = 12, scale = 2, nullable = false)
    private BigDecimal defaultBudget = BigDecimal.ZERO;

    private Integer sortOrder = 0;

    private boolean active = true;

    private Instant createdAt = Instant.now();
}
