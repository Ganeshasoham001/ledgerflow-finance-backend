package com.fintrack.backend.model;

import jakarta.persistence.*;
import lombok.Data;
import java.time.Instant;

@Data
@Entity
@Table(name = "fin_server_config")
public class FinanceServerConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "server_name", unique = true, nullable = false, length = 64)
    private String serverName;

    @Column(name = "url", nullable = false, length = 500)
    private String url = "";

    @Column(name = "is_active", nullable = false, length = 1)
    private String isActive = "N";

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
