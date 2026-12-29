package com.fintrack.backend.repository;

import com.fintrack.backend.model.FinanceServerConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FinanceServerConfigRepository extends JpaRepository<FinanceServerConfig, Long> {
    List<FinanceServerConfig> findAllByOrderByIdAsc();
    Optional<FinanceServerConfig> findByServerNameIgnoreCase(String serverName);
}
