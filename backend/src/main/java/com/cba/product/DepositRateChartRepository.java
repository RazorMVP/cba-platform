package com.cba.product;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DepositRateChartRepository extends JpaRepository<DepositRateChart, UUID> {

    /** A product's charts, the latest first. */
    List<DepositRateChart> findByProductIdOrderByEffectiveFromDesc(UUID productId);

    Optional<DepositRateChart> findByIdAndProductId(UUID id, UUID productId);

    /** The charts of a product in force on {@code date}; at most one, since overlapping charts are refused. */
    @Query("SELECT c FROM DepositRateChart c WHERE c.productId = :productId AND c.effectiveFrom <= :date"
            + " AND (c.effectiveTo IS NULL OR c.effectiveTo >= :date) ORDER BY c.effectiveFrom DESC")
    List<DepositRateChart> findInForce(@Param("productId") UUID productId, @Param("date") LocalDate date);
}
