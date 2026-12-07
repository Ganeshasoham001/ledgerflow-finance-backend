package com.fintrack.backend.repository;

import com.fintrack.backend.model.FinanceGoal;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface FinanceGoalRepository extends JpaRepository<FinanceGoal, Long> {
    List<FinanceGoal> findByOwnerUsernameOrderByCompletedAscTargetDateAscIdDesc(String ownerUsername);
    List<FinanceGoal> findAllByOrderByCompletedAscTargetDateAscIdDesc();
}
