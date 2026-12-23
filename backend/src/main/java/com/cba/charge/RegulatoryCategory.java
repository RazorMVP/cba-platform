package com.cba.charge;

/**
 * The kind of loan fee a regulator caps (L.4). A charge definition carries one of the fee categories; the caps table
 * also has {@link #TOTAL_LENDING_FEES}, the limit on all lending fees of a loan together.
 */
public enum RegulatoryCategory {
    MANAGEMENT_FEE,
    FACILITY_ENHANCEMENT_FEE,
    RESTRUCTURING_FEE,
    COMMITMENT_FEE,
    PENAL_CHARGE,
    /** Caps only — never a charge's own category. */
    TOTAL_LENDING_FEES
}
