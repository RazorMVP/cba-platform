package com.cba.audit;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface DecisionReasonRepository extends JpaRepository<DecisionReason, UUID> {
    List<DecisionReason> findByEntityTypeAndEntityIdOrderByGivenAtDesc(String entityType, String entityId);
}
