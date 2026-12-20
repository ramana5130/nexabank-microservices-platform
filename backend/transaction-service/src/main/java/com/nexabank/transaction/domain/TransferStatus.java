package com.nexabank.transaction.domain;

public enum TransferStatus {
    /** Recorded but the outcome at Account Service is not yet known. Safe to retry with the same idempotency key. */
    PENDING,
    COMPLETED,
    FAILED
}
