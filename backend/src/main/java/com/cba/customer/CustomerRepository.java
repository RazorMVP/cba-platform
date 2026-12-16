package com.cba.customer;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface CustomerRepository extends JpaRepository<Customer, UUID> {

    boolean existsByExternalId(String externalId);
    java.util.Optional<Customer> findByKeycloakId(String keycloakId);

    Page<Customer> findByKycStatus(KycStatus kycStatus, Pageable pageable);

    /** Customer-number search (names go through the blind index — see searchByNumberOrName). */
    Page<Customer> findByExternalIdContainingIgnoreCase(String externalId, Pageable pageable);

    Page<Customer> findByKycStatusAndExternalIdContainingIgnoreCase(KycStatus kycStatus, String externalId, Pageable pageable);

    /**
     * Customer number (part of it, {@code like} already lower-cased and escaped) or name: the name
     * index must contain every hash in {@code tokens} ({@link CustomerNameIndex#queryTokens}). Never
     * call it with empty {@code tokens} — every array includes the empty array, so it would match all.
     */
    @Query("""
            SELECT c FROM Customer c
            WHERE lower(c.externalId) LIKE :like ESCAPE '\\'
               OR array_includes(c.nameIndex, :tokens)""")
    Page<Customer> searchByNumberOrName(@Param("like") String like, @Param("tokens") String[] tokens, Pageable pageable);

    @Query("""
            SELECT c FROM Customer c
            WHERE c.kycStatus = :kycStatus
              AND (lower(c.externalId) LIKE :like ESCAPE '\\'
                   OR array_includes(c.nameIndex, :tokens))""")
    Page<Customer> searchByKycStatusAndNumberOrName(@Param("kycStatus") KycStatus kycStatus, @Param("like") String like,
                                                    @Param("tokens") String[] tokens, Pageable pageable);

    @Query("SELECT c FROM Customer c WHERE c.kycStatus = :status ORDER BY c.createdAt DESC")
    Page<Customer> findByKycStatusOrderByCreatedAt(KycStatus status, Pageable pageable);

    long countByKycStatus(KycStatus kycStatus);
}
