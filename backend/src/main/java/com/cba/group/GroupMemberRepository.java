package com.cba.group;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface GroupMemberRepository extends JpaRepository<GroupMember, UUID> {
    List<GroupMember> findByGroupIdAndActiveTrue(UUID groupId);
    List<GroupMember> findByCustomerIdAndActiveTrue(UUID customerId);
    boolean existsByGroupIdAndCustomerId(UUID groupId, UUID customerId);

    /** The membership row, active or not: (group, customer) is unique, so a removed member re-joins on this row. */
    java.util.Optional<GroupMember> findByGroupIdAndCustomerId(UUID groupId, UUID customerId);

    long countByGroupIdAndActiveTrue(UUID groupId);

    /** Active members per group, for the given groups (rows: group id, count). */
    @org.springframework.data.jpa.repository.Query("SELECT m.group.id, COUNT(m) FROM GroupMember m"
            + " WHERE m.active = true AND m.group.id IN :groupIds GROUP BY m.group.id")
    List<Object[]> countActiveByGroupIds(@org.springframework.data.repository.query.Param("groupIds") java.util.Collection<UUID> groupIds);
}
