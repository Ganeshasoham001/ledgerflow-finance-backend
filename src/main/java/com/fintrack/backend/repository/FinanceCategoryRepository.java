package com.fintrack.backend.repository;

import com.fintrack.backend.model.FinanceCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface FinanceCategoryRepository extends JpaRepository<FinanceCategory, Long> {
    List<FinanceCategory> findByOwnerUsernameOrderBySortOrderAscNameAsc(String ownerUsername);
    List<FinanceCategory> findByOwnerUsernameAndActiveTrueOrderBySortOrderAscNameAsc(String ownerUsername);
    List<FinanceCategory> findAllByOrderBySortOrderAscNameAsc();
    Optional<FinanceCategory> findByOwnerUsernameAndNameIgnoreCaseAndTypeIgnoreCase(String ownerUsername, String name, String type);
    Optional<FinanceCategory> findByOwnerUsernameAndNameIgnoreCase(String ownerUsername, String name);
}
