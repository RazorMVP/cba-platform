package com.cba.audit;

/** Why a decision reason was redacted. A code, never free text: the basis is recorded in the audit log. */
public enum RedactionBasis {
    /** The person the reason is about asked for it to be erased (NDPA 2023 s.34). */
    DATA_SUBJECT_REQUEST,
    /** The Data Protection Officer instructed it. */
    DPO_INSTRUCTION,
    /** The reason was typed on the wrong record or holds something it shouldn't. */
    RECORDED_IN_ERROR
}
