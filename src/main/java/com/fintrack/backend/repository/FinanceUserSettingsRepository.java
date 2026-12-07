package com.fintrack.backend.repository;

import com.fintrack.backend.model.FinanceUserSettings;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface FinanceUserSettingsRepository extends JpaRepository<FinanceUserSettings, Long> {
    Optional<FinanceUserSettings> findByOwnerUsernameIgnoreCase(String ownerUsername);
}
