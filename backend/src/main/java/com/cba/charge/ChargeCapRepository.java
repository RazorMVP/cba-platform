package com.cba.charge;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ChargeCapRepository extends JpaRepository<ChargeCap, UUID> {

    List<ChargeCap> findAllByOrderByCategoryAscEffectiveFromDesc();

    List<ChargeCap> findByCategory(RegulatoryCategory category);
}
