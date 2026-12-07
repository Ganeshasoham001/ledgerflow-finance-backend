package com.fintrack.backend.repository;

import com.fintrack.backend.model.FinanceTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDate;
import java.util.List;

public interface FinanceTransactionRepository extends JpaRepository<FinanceTransaction, Long> {

    List<FinanceTransaction> findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(String ownerUsername, LocalDate start, LocalDate end);
    List<FinanceTransaction> findByTxDateBetweenOrderByTxDateDescIdDesc(LocalDate start, LocalDate end);

    List<FinanceTransaction> findByOwnerUsernameOrderByTxDateDescIdDesc(String ownerUsername);
    List<FinanceTransaction> findAllByOrderByTxDateDescIdDesc();

    long countByCategoryId(Long categoryId);
    List<FinanceTransaction> findByCategoryId(Long categoryId);

    @Modifying
    @Query("UPDATE FinanceTransaction t SET t.categoryName = :newName WHERE t.categoryId = :catId")
    void updateCategoryNameByCategoryId(@Param("catId") Long catId, @Param("newName") String newName);

    @Modifying
    @Query("UPDATE FinanceTransaction t SET t.categoryId = :targetId, t.categoryName = :targetName, t.type = :targetType WHERE t.categoryId = :sourceId")
    void reassignCategory(@Param("sourceId") Long sourceId, @Param("targetId") Long targetId, @Param("targetName") String targetName, @Param("targetType") String targetType);

    void deleteByCategoryId(Long categoryId);
}
