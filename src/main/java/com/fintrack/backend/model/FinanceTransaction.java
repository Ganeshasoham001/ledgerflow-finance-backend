package com.fintrack.backend.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

@Data
@Entity
@Table(
    name = "fin_transactions",
    indexes = {
        @Index(name = "idx_fin_tx_owner_date", columnList = "owner_username, tx_date"),
        @Index(name = "idx_fin_tx_category", columnList = "category_id")
    }
)
public class FinanceTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_username", nullable = false)
    private String ownerUsername = "Soham";

    @Column(name = "tx_date", nullable = false)
    private LocalDate txDate;

    @Column(nullable = false, length = 500)
    private String description;

    @Column(name = "category_id")
    private Long categoryId;

    @Column(nullable = false)
    private String categoryName;

    @Column(nullable = false)
    private String type = "EXPENSE"; // EXPENSE, INCOME, SAVINGS

    @Column(precision = 12, scale = 2, nullable = false)
    private BigDecimal amount;

    private String paymentMethod = "UPI"; // UPI, CASH, CARD, BANK_TRANSFER, WALLET

    @Column(length = 1000)
    private String notes;

    @Column(length = 500)
    private String tags;

    private boolean recurring = false;

    private Long recurringRuleId;

    private String source = "MANUAL"; // MANUAL, EXCEL_IMPORT, RECURRING

    private Instant createdAt = Instant.now();

    private Instant updatedAt = Instant.now();
}
