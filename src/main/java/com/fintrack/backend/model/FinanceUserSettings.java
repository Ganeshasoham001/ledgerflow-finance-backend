package com.fintrack.backend.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.Instant;

@Data
@Entity
@Table(name = "fin_settings")
public class FinanceUserSettings {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_username", unique = true, nullable = false)
    private String ownerUsername = "Soham";

    private String currencySymbol = "₹";

    private String currencyCode = "INR";

    @Column(precision = 12, scale = 2)
    private BigDecimal monthlyBudgetCap = new BigDecimal("23000.00");

    @Column(precision = 12, scale = 2)
    private BigDecimal monthlyIncomeTarget = new BigDecimal("50000.00");

    private String weekStartsOn = "SUNDAY";

    private boolean excelSeeded = false;

    private Instant updatedAt = Instant.now();
}
