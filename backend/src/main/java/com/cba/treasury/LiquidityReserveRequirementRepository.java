package com.cba.treasury;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LiquidityReserveRequirementRepository extends JpaRepository<LiquidityReserveRequirement, UUID> {
    List<LiquidityReserveRequirement> findByActiveTrue();
    /** Any rule for the currency, in force or deleted — {@code currency_code} is unique, so a re-created rule reuses it. */
    Optional<LiquidityReserveRequirement> findByCurrencyCode(String currencyCode);
    /** The rule in force for the currency, if any. */
    Optional<LiquidityReserveRequirement> findByCurrencyCodeAndActiveTrue(String currencyCode);
    Optional<LiquidityReserveRequirement> findByIdAndActiveTrue(UUID id);
}
