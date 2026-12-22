package com.cba.group;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface GroupRepository extends JpaRepository<Group, UUID> {
    List<Group> findByOfficeId(UUID officeId);
    List<Group> findByCenterId(UUID centerId);
    List<Group> findByStatus(Group.Status status);

    long countByCenterId(UUID centerId);

    /** Groups per center (rows: center id, count). */
    @org.springframework.data.jpa.repository.Query("SELECT g.center.id, COUNT(g) FROM Group g WHERE g.center IS NOT NULL GROUP BY g.center.id")
    List<Object[]> countByCenter();
}
