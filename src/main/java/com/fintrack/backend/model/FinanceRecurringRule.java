package com.fintrack.backend.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.Instant;

@Data
@Entity
@Table(name = "fin_recurring_rules")
public class FinanceRecurringRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_username", nullable = false)
    private String ownerUsername = "Soham";

    @Column(nullable = false)
    private String description;

    private Long categoryId;

    @Column(nullable = false)
    private String categoryName;

    @Column(nullable = false)
    private String type = "EXPENSE";

    @Column(precision = 12, scale = 2, nullable = false)
    private BigDecimal amount;

    private String paymentMethod = "UPI";

    private Integer dayOfMonth = 1;

    private boolean active = true;

    private String lastPostedMonth; // e.g. "2026-11"

    private Instant createdAt = Instant.now();
}
