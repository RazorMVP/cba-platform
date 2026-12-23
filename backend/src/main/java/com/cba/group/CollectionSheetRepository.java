package com.cba.group;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CollectionSheetRepository extends JpaRepository<CollectionSheet, UUID> {
    List<CollectionSheet> findByGroupId(UUID groupId);

    List<CollectionSheet> findByGroupIdOrderByMeetingDateDesc(UUID groupId);
    Optional<CollectionSheet> findByGroupIdAndMeetingDate(UUID groupId, LocalDate meetingDate);

    /** The sheet, row-locked until the transaction ends: two saves of one sheet run one after the other (G1b). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM CollectionSheet s WHERE s.id = :id")
    Optional<CollectionSheet> findByIdForUpdate(@Param("id") UUID id);
}
