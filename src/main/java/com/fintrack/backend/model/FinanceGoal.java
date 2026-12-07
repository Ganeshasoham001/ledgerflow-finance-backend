package com.fintrack.backend.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

@Data
@Entity
@Table(name = "fin_goals")
public class FinanceGoal {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_username", nullable = false)
    private String ownerUsername = "Soham";

    @Column(nullable = false)
    private String title;

    private String emoji = "🎯";

    private String color = "#0F766E";

    @Column(precision = 12, scale = 2, nullable = false)
    private BigDecimal targetAmount;

    @Column(precision = 12, scale = 2, nullable = false)
    private BigDecimal savedAmount = BigDecimal.ZERO;

    private LocalDate targetDate;

    @Column(length = 500)
    private String notes;

    private boolean completed = false;

    private Instant createdAt = Instant.now();
}
