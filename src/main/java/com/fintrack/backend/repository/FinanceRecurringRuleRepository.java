package com.fintrack.backend.repository;

import com.fintrack.backend.model.FinanceRecurringRule;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface FinanceRecurringRuleRepository extends JpaRepository<FinanceRecurringRule, Long> {
    List<FinanceRecurringRule> findByOwnerUsernameOrderByDayOfMonthAscIdAsc(String ownerUsername);
    List<FinanceRecurringRule> findAllByOrderByDayOfMonthAscIdAsc();
}
